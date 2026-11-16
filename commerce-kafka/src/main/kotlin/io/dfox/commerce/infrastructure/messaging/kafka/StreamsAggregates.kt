package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.inventory.ReservationRepository
import io.dfox.commerce.domain.inventory.RestockRepository
import io.dfox.commerce.domain.operations.deadletter.DeadLetterRepository
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.RefundRepository
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.infrastructure.avro.AvroCodec
import io.dfox.commerce.infrastructure.avro.ProcessorAnswer
import io.dfox.commerce.infrastructure.avro.ProcessorCall
import io.dfox.commerce.infrastructure.avro.RemoteAvro
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import io.dfox.commerce.service.now
import org.apache.kafka.common.utils.Utils
import org.apache.kafka.streams.Topology
import org.apache.kafka.streams.state.KeyValueBytesStoreSupplier
import org.apache.kafka.streams.state.Stores
import org.apache.kafka.streams.state.ReadOnlyKeyValueStore
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The aggregates whose saves go through Kafka Streams as commands, as each node runs them. Every
 * node runs the same topology, [AggregatesTopology], on Kafka Streams. A save on any node sends
 * its command to the partition its aggregate's key goes to, and waits for the reply. It then waits
 * until this node's copy of the aggregate shows it, so a read straight after it sees the change,
 * as it would have from the store. What runs the topology is the runner [runnerFor] makes, which
 * for a node is Kafka Streams on the broker, with topics named from [prefix] in [partitions] partitions,
 * and its stores as [stores] makes them.
 */
class StreamsAggregates internal constructor(
    private val prefix: String,
    private val partitions: Int,
    private val waitLimit: Duration,
    private val clock: () -> Instant,
    private val stores: (String) -> KeyValueBytesStoreSupplier,
    runnerFor: (topology: Topology, names: List<String>) -> CommandRunner
) : AutoCloseable {

    constructor(
        config: KafkaConfig,
        stateDirectory: Path = createTempDirectory("commerce-aggregates"),
        waitLimit: Duration = 30.seconds,
        clock: () -> Instant = ::now
    ) : this(config.prefix, config.partitions, waitLimit, clock, Stores::persistentKeyValueStore, { topology, names ->
        KafkaCommandRunner(config, stateDirectory, waitLimit, topology, names)
    })

    private val specs: List<AggregateSpec<*, *>> =
        listOf(AttributeSpec.spec, ProductSpec.spec, CartSpec.spec, CheckoutSpec.spec, OrderSpec.spec, ReservationSpec.spec, RestockSpec.spec, RefundSpec.spec, DeadLetterSpec.spec)

    private val commands: List<CommandSpec<*, *, *>> = listOf(StockSpec.commands)

    /** The attributes, saved through Streams */
    val attributeRepository: AttributeRepository = StreamsAttributeRepository(this)

    /** The products, saved through Streams */
    val productRepository: ProductRepository = StreamsProductRepository(this)

    /** The carts, saved through Streams */
    val cartRepository: CartRepository = StreamsCartRepository(this)

    /** The checkouts, saved through Streams, with what sales tells the other contexts of them */
    val checkoutRepository: CheckoutRepository = StreamsCheckoutRepository(this)

    /** The orders, saved through Streams, with what sales tells the other contexts of them */
    val orderRepository: OrderRepository = StreamsOrderRepository(this)

    /** Each product's stock, changed by commands through Streams */
    val inventoryRepository: InventoryRepository = StreamsInventoryRepository(this)

    /** The reservations, saved through Streams */
    val reservationRepository: ReservationRepository = StreamsReservationRepository(this)

    /** The finished restocks, saved through Streams, which publishes them */
    val restockRepository: RestockRepository = StreamsRestockRepository(this)

    /** The refunds' outcomes, saved through Streams, which publishes them */
    val refundRepository: RefundRepository = StreamsRefundRepository(this)

    /** The dead letters, saved through Streams */
    val deadLetterRepository: DeadLetterRepository = StreamsDeadLetterRepository(this)

    // A payment's IDs go to its partition, so its calls are all answered by one task
    private val rules = FakeProcessorRules { key, random -> idWith(key, random) }

    /** The fake payment processor, whose calls are answered through Streams */
    val paymentProcessor: StreamsPaymentProcessor = StreamsPaymentProcessor(this)

    // The topology needs the rules, which need this, so it's built once this is
    private val runner: CommandRunner by lazy {
        val topology = AggregatesTopology.build(prefix, specs, commands, stores) { builder, storeOf ->
            PaymentCallsTopology.add(builder, prefix, rules, clock, storeOf)
        }
        runnerFor(topology, (specs + commands.map { it.aggregate }).map { it.name } + PaymentCallsTopology.name)
    }

    /** Starts running the topology, in [scope], and returns once this node's saves can be answered */
    suspend fun start(scope: CoroutineScope) = runner.start(scope)

    /**
     * Sends [event] as a command and waits for its reply, and if it was saved, until this node's
     * copy shows it. One that conflicts waits until this node's copy shows the version it
     * conflicted with, so a caller that reads the aggregate to see what beat it finds it.
     *
     * @throws IllegalStateException if no reply comes in time, since the command may or may not
     * have been saved, which only a person can sort out
     */
    internal suspend fun <E : Any, S : Any> propose(spec: AggregateSpec<E, S>, event: E): CommandReply {
        val avro = spec.events.toAvro(event)
        val key = spec.keyOf(event)
        val answer = send(spec.name, key, AvroCodec.encode(avro), TYPE_HEADER to AvroCodec.typeOf(avro))
        if (answer == CommandReply.Accepted) {
            if (spec.removes(event)) {
                await("$key to be removed") { find(spec, key) == null }
            }
            else {
                awaitVersion(spec, key, spec.sequenceNumberOf(event))
            }
        }
        else if (answer is CommandReply.Conflict) {
            awaitVersion(spec, key, answer.current)
        }
        return answer
    }

    /**
     * Sends [command] to be run on its aggregate and waits for its reply, and if it saved an
     * event, until this node's copy shows it
     *
     * @throws IllegalStateException if no reply comes in time, as for [propose]
     */
    internal suspend fun <C : Any, S : Any> handle(command: CommandSpec<C, *, S>, change: C): CommandReply {
        val key = command.keyOf(change)
        val answer = send(command.aggregate.name, key, command.encode(change))
        if (answer is CommandReply.Handled && answer.sequenceNumber != null) {
            awaitVersion(command.aggregate, key, answer.sequenceNumber)
        }
        return answer
    }

    /**
     * Sends [call] to the payment processor, and waits for its answer, and until this node's copy
     * of its records shows it
     *
     * @throws IllegalStateException if no answer comes in time, as for [propose]
     */
    internal suspend fun call(call: ProcessorCall): ProcessorAnswer {
        val reply = send(PaymentCallsTopology.name, FakeProcessorRules.keyOf(call), RemoteAvro.encodeCall(call))
        if (reply !is CommandReply.Answered) {
            throw IllegalStateException("A call to the payment processor got $reply")
        }
        val answer = PaymentCallsTopology.answerOf(FakeProcessorRules.idempotencyKeyOf(call))
        await("the answer to $call") { stateOf(PaymentCallsTopology.name).get(answer) != null }
        return reply.answer
    }

    /** The payment processor's record under [key], as this node's copy has it, or null if there's none */
    internal fun findWebhook(key: String): PaymentEvent? = stateOf(PaymentCallsTopology.name).get(key)?.let(PaymentCallsTopology::decode)

    /** The payment processor's records under the keys from [from] to [to], in order */
    internal fun findWebhooks(from: String, to: String): List<PaymentEvent> =
        stateOf(PaymentCallsTopology.name).range(from, to).use { webhooks ->
            webhooks.asSequence().map { webhook -> PaymentCallsTopology.decode(webhook.value) }.toList()
        }

    /** Sends [value] to the commands of what's [name]d, in [key]'s partition, and waits for its reply */
    private suspend fun send(name: String, key: String, value: ByteArray, vararg headers: Pair<String, String>): CommandReply =
        runner.send(name, key, value, headers.toList())

    /** Waits until this node's copy of [key]'s aggregate is at [version] or later */
    private suspend fun <S : Any> awaitVersion(spec: AggregateSpec<*, S>, key: String, version: Int) =
        await("$key to be at $version") { (find(spec, key)?.let(spec.versionOf) ?: -1) >= version }

    /** The aggregate with [key], as this node's copy has it, or null if there's none */
    internal fun <S : Any> find(spec: AggregateSpec<*, S>, key: String): S? =
        stateOf(spec.name).get(StateKeys.aggregateOf(key))?.let { bytes ->
            spec.state.decode(bytes).getOrElse { error -> throw IllegalStateException("$key can't be read: ${error.reason}") }
        }

    /** The aggregate at [place] in one of [spec]'s lists, or null if none is there */
    internal fun <S : Any> findAt(spec: AggregateSpec<*, S>, place: String): S? =
        stateOf(spec.name).get(StateKeys.indexOf(place))?.let { key -> find(spec, String(key)) }

    /** The aggregate with [key] as it was at [version], for one that keeps its history, or null if it never was */
    internal fun <S : Any> findVersion(spec: AggregateSpec<*, S>, key: String, version: Int): S? =
        stateOf(spec.name).get(StateKeys.versionOf(key, version))?.let { bytes ->
            spec.state.decode(bytes).getOrElse { error -> throw IllegalStateException("$key at $version can't be read: ${error.reason}") }
        }

    /** [key]'s events from [from] to [to], in order, for one that keeps its history. Empty if it has none. */
    internal fun <E : Any> findEvents(spec: AggregateSpec<E, *>, key: String, from: Int, to: Int): List<E> =
        stateOf(spec.name).range(StateKeys.eventOf(key, from), StateKeys.eventOf(key, to)).use { events ->
            events.asSequence().map { event ->
                AvroCodec.decodeValue(event.value)
                    .andThen(spec.events::fromAvro)
                    .getOrElse { error -> throw IllegalStateException("${event.key} can't be read: ${error.reason}") }
            }.toList()
        }

    /**
     * An ID from [random] whose key goes to the same partition as [key], so that the task that
     * checks [key] is the one that saves it. About one ID in as many as there are partitions does.
     */
    internal fun <I : Any> idWith(key: String, random: () -> I): I {
        val partition = partitionOf(key)
        return generateSequence(random).first { id -> partitionOf(id.toString()) == partition }
    }

    // The same hash as the producer's, and the log's, so a key's commands and events share a partition number
    private fun partitionOf(key: String): Int = Utils.toPositive(Utils.murmur2(key.toByteArray())) % partitions

    /** Every count [spec]'s aggregates are in, by name. One with none in it isn't there. */
    internal fun findCounts(spec: AggregateSpec<*, *>): Map<String, Int> =
        stateOf(spec.name).range(StateKeys.countOf(""), StateKeys.countOf("\uffff")).use { counts ->
            counts.asSequence().associate { count -> count.key.removePrefix(StateKeys.countOf("")) to String(count.value).toInt() }
        }

    /** Up to [limit] of the aggregates at places in [spec]'s lists from [from] to [to], in order */
    internal fun <S : Any> findBetween(spec: AggregateSpec<*, S>, from: String, to: String, limit: Int): List<S> {
        val keys = stateOf(spec.name).range(from, to).use { places ->
            places.asSequence().take(limit).map { place -> String(place.value) }.toList()
        }
        return keys.mapNotNull { key -> find(spec, key) }
    }

    private fun stateOf(name: String): ReadOnlyKeyValueStore<String, ByteArray> = runner.stateOf(name)

    /** Waits up to [limit] until [done], which can block, checking again every [CHECK_EVERY] */
    private suspend fun await(what: String, limit: Duration = waitLimit, done: () -> Boolean) {
        val deadline = System.nanoTime() + limit.inWholeNanoseconds
        while (!withContext(Dispatchers.IO) { runCatching(done).getOrDefault(false) }) {
            if (System.nanoTime() > deadline) {
                throw IllegalStateException("Waited $limit for $what")
            }
            delay(CHECK_EVERY)
        }
    }

    override fun close() = runner.close()

    private companion object {
        val CHECK_EVERY = 10.milliseconds
    }
}
