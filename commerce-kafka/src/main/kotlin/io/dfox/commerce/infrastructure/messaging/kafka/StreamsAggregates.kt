package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrThrow
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.infrastructure.avro.AvroCodec
import io.dfox.commerce.infrastructure.avro.ProcessorAnswer
import io.dfox.commerce.infrastructure.avro.ProcessorCall
import io.dfox.commerce.infrastructure.avro.RemoteAvro
import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.ReservationSpec
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.RestockSpec
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.attribute.AttributeSpec
import io.dfox.commerce.infrastructure.messaging.kafka.sales.shopper.ShopperSpec
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.family.ProductFamilySpec
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.showcase.ShowcaseSpec
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.product.ProductSpec
import io.dfox.commerce.infrastructure.messaging.kafka.payments.PaymentCallsTopology
import io.dfox.commerce.infrastructure.messaging.kafka.payments.RefundSpec
import io.dfox.commerce.infrastructure.messaging.kafka.sales.cart.CartSpec
import io.dfox.commerce.infrastructure.messaging.kafka.sales.checkout.CheckoutSpec
import io.dfox.commerce.infrastructure.messaging.kafka.sales.order.OrderSpec
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import io.dfox.commerce.service.now
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Tags
import io.micrometer.core.instrument.Timer
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import org.apache.kafka.common.utils.Utils
import org.apache.kafka.streams.Topology
import org.apache.kafka.streams.state.KeyValueBytesStoreSupplier
import org.apache.kafka.streams.state.Stores
import org.apache.kafka.streams.state.ReadOnlyKeyValueStore
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The aggregates whose saves go through Kafka Streams as commands, as each node runs them, which
 * each Streams repository, and the fake payment processor, is built on.
 *
 * Every node runs the same topology, [AggregatesTopology], on Kafka Streams. A save on any node sends
 * its command to the partition its aggregate's key goes to, and waits for the reply. It then waits
 * until this node's copy of the aggregate shows it, so a read straight after it sees the change, as
 * it would have from the store. Each save and payment call is timed.
 */
class StreamsAggregates internal constructor(
    private val prefix: String,
    private val partitions: Int,
    private val waitLimit: Duration,
    private val clock: () -> Instant,
    private val stores: (String) -> KeyValueBytesStoreSupplier,
    // Records nothing unless a node hands in a registry, as tests needn't
    private val meters: MeterRegistry = CompositeMeterRegistry(),
    runnerFor: (topology: Topology, names: List<String>) -> CommandRunner
) : AutoCloseable {

    /**
     * Runs the topology on Kafka Streams on the broker.
     *
     * @param config where the broker is, and how many partitions the topics have
     * @param stateDirectory where Kafka Streams keeps its stores on this node
     * @param waitLimit how long a save waits for its reply, and for this node's copy to show it
     * @param clock the time, which the payment processor's webhooks are made at
     * @param meters where saves and payment calls are timed, which records nothing unless a node hands
     * in a registry
     */
    constructor(
        config: KafkaConfig,
        stateDirectory: Path = createTempDirectory("commerce-aggregates"),
        waitLimit: Duration = 30.seconds,
        clock: () -> Instant = ::now,
        meters: MeterRegistry = CompositeMeterRegistry()
    ) : this(config.prefix, config.partitions, waitLimit, clock, Stores::persistentKeyValueStore, meters, { topology, names ->
        KafkaCommandRunner(config, stateDirectory, waitLimit, topology, names, meters)
    })

    private val specs: List<AggregateSpec<*, *>> =
        listOf(AttributeSpec.spec, ProductSpec.spec, ProductFamilySpec.spec, ShowcaseSpec.spec, CartSpec.spec, ShopperSpec.spec, CheckoutSpec.spec, OrderSpec.spec, ReservationSpec.spec, RestockSpec.spec, RefundSpec.spec, DeadLetterSpec.spec)

    private val commands: List<CommandSpec<*, *, *>> = listOf(StockSpec.commands)

    // A payment's IDs go to its partition, so its calls are all answered by one task
    private val rules = FakeProcessorRules { key, random -> idWith(key, random) }

    // The topology needs the rules, which need this, so it's built once this is
    private val runner: CommandRunner by lazy {
        val topology = AggregatesTopology.build(prefix, specs, commands, stores) { builder, storeOf ->
            PaymentCallsTopology.add(builder, prefix, rules, clock, storeOf)
        }
        runnerFor(topology, (specs + commands.map { it.aggregate }).map { it.name } + PaymentCallsTopology.name)
    }

    /**
     * Starts running the topology, and returns once this node's saves can be answered. From then on,
     * the meters also show how many dead letters are waiting, which every node reads from its own copy,
     * so each gives the same number.
     *
     * @param scope the scope it runs in
     */
    suspend fun start(scope: CoroutineScope) {
        runner.start(scope)
        val _ = Gauge.builder(DEAD_LETTERS_WAITING) { findCounts(DeadLetterSpec.spec).values.sum() }.register(meters)
    }

    /**
     * Sends an event as a command and waits for its reply, and if it was saved, until this node's copy
     * shows it. One that conflicts waits until this node's copy shows the version it conflicted with, so
     * a caller that reads the aggregate to see what beat it finds it.
     *
     * @param spec the aggregate's spec
     * @param event the event the save proposes
     * @return the reply
     * @throws IllegalStateException if no reply comes in time, since the command may or may not have
     * been saved, which only a person can sort out
     */
    internal suspend fun <E : Any, S : Any> propose(spec: AggregateSpec<E, S>, event: E): CommandReply {
        val started = System.nanoTime()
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
        timerOf(SAVES, "aggregate" to spec.name, "reply" to answer.javaClass.simpleName).record(System.nanoTime() - started, TimeUnit.NANOSECONDS)
        return answer
    }

    /**
     * Sends a command to be run on its aggregate and waits for its reply, and if it saved an event,
     * until this node's copy shows it.
     *
     * @param command the aggregate's command spec
     * @param change the command
     * @return the reply
     * @throws IllegalStateException if no reply comes in time, as for [propose]
     */
    internal suspend fun <C : Any, S : Any> handle(command: CommandSpec<C, *, S>, change: C): CommandReply {
        val started = System.nanoTime()
        val key = command.keyOf(change)
        val answer = send(command.aggregate.name, key, command.encode(change))
        if (answer is CommandReply.Handled && answer.sequenceNumber != null) {
            awaitVersion(command.aggregate, key, answer.sequenceNumber)
        }
        timerOf(SAVES, "aggregate" to command.aggregate.name, "reply" to answer.javaClass.simpleName).record(System.nanoTime() - started, TimeUnit.NANOSECONDS)
        return answer
    }

    /**
     * Sends a call to the payment processor, and waits for its answer, and until this node's copy of
     * its records shows it.
     *
     * @param call the call
     * @return the processor's answer
     * @throws IllegalStateException if no answer comes in time, as for [propose]
     */
    internal suspend fun call(call: ProcessorCall): ProcessorAnswer {
        val started = System.nanoTime()
        val reply = send(PaymentCallsTopology.name, FakeProcessorRules.keyOf(call), RemoteAvro.encodeCall(call))
        if (reply !is CommandReply.Answered) {
            throw IllegalStateException("A call to the payment processor got $reply")
        }
        val answer = PaymentCallsTopology.answerOf(FakeProcessorRules.idempotencyKeyOf(call))
        await("the answer to $call") { stateOf(PaymentCallsTopology.name).get(answer) != null }
        timerOf(PAYMENT_CALLS, "call" to call.javaClass.simpleName, "answer" to reply.answer.javaClass.simpleName)
            .record(System.nanoTime() - started, TimeUnit.NANOSECONDS)
        return reply.answer
    }

    /**
     * The timer [name]d, labelled by [tags], with buckets so Prometheus can work out percentiles
     * across every node. The registry keeps one per name and labels, so asking again finds it.
     */
    private fun timerOf(name: String, vararg tags: Pair<String, String>): Timer =
        Timer.builder(name)
            .tags(tags.fold(Tags.empty()) { all, (tag, value) -> all.and(tag, value) })
            .publishPercentileHistogram()
            .register(meters)

    /**
     * Finds one of the payment processor's records in this node's copy.
     *
     * @param key the record's key
     * @return the webhook, or null if there's none
     */
    internal fun findWebhook(key: String): PaymentEvent? = stateOf(PaymentCallsTopology.name).get(key)?.let(
        PaymentCallsTopology::decode)

    /**
     * Finds a range of the payment processor's records in this node's copy.
     *
     * @param from the first key
     * @param to the last key
     * @return the webhooks under the keys between them, in order
     */
    internal fun findWebhooks(from: String, to: String): List<PaymentEvent> =
        stateOf(PaymentCallsTopology.name).range(from, to).use { webhooks ->
            webhooks.asSequence().map { webhook -> PaymentCallsTopology.decode(webhook.value) }.toList()
        }

    /**
     * Sends [value] to the commands of what's [name]d, in [key]'s partition, with the [CorrelationId]
     * in the caller's context, if any, which everything it writes carries, and waits for its reply
     */
    private suspend fun send(name: String, key: String, value: ByteArray, vararg headers: Pair<String, String>): CommandReply {
        val correlationId = currentCoroutineContext()[CorrelationId]?.let { CORRELATION_ID_HEADER to it.toString() }
        return runner.send(name, key, value, headers.toList() + listOfNotNull(correlationId))
    }

    /** Waits until this node's copy of [key]'s aggregate is at [version] or later */
    private suspend fun <S : Any> awaitVersion(spec: AggregateSpec<*, S>, key: String, version: Int) =
        await("$key to be at $version") { (find(spec, key)?.let(spec.versionOf) ?: -1) >= version }

    /**
     * Finds an aggregate in this node's copy.
     *
     * @param spec the aggregate's spec
     * @param key the aggregate's key
     * @return the aggregate, or null if there's none
     */
    internal fun <S : Any> find(spec: AggregateSpec<*, S>, key: String): S? =
        stateOf(spec.name).get(StateKeys.aggregateOf(key))?.let { bytes ->
            spec.state.decode(bytes).getOrThrow { error -> IllegalStateException("$key can't be read: ${error.reason}") }
        }

    /**
     * Finds the aggregate at a place in one of its lists, in this node's copy.
     *
     * @param spec the aggregate's spec
     * @param place the place
     * @return the aggregate, or null if none is there
     */
    internal fun <S : Any> findAt(spec: AggregateSpec<*, S>, place: String): S? =
        stateOf(spec.name).get(StateKeys.indexOf(place))?.let { key -> find(spec, String(key)) }

    /**
     * Finds an aggregate as it was, for one that keeps its history, in this node's copy.
     *
     * @param spec the aggregate's spec
     * @param key the aggregate's key
     * @param version the version
     * @return the aggregate at that version, or null if it never was
     */
    internal fun <S : Any> findVersion(spec: AggregateSpec<*, S>, key: String, version: Int): S? =
        stateOf(spec.name).get(StateKeys.versionOf(key, version))?.let { bytes ->
            spec.state.decode(bytes).getOrThrow { error -> IllegalStateException("$key at $version can't be read: ${error.reason}") }
        }

    /**
     * Finds an aggregate's events, for one that keeps its history, in this node's copy.
     *
     * @param spec the aggregate's spec
     * @param key the aggregate's key
     * @param from the first sequence number
     * @param to the last sequence number
     * @return the events between them, in order, or an empty list if it has none
     */
    internal fun <E : Any> findEvents(spec: AggregateSpec<E, *>, key: String, from: Int, to: Int): List<E> =
        stateOf(spec.name).range(StateKeys.eventOf(key, from), StateKeys.eventOf(key, to)).use { events ->
            events.asSequence().map { event ->
                AvroCodec.decodeValue(event.value)
                    .andThen(spec.events::fromAvro)
                    .getOrThrow { error -> IllegalStateException("${event.key} can't be read: ${error.reason}") }
            }.toList()
        }

    /**
     * Makes an ID whose key goes to the same partition as another key, so that the task that checks
     * that key is the one that saves it. About one ID in as many as there are partitions does, so it
     * makes IDs until one does.
     *
     * @param key the key to share a partition with
     * @param random makes an ID
     * @return the first ID that shares its partition
     */
    internal fun <I : Any> idWith(key: String, random: () -> I): I {
        val partition = partitionOf(key)
        return generateSequence(random).first { id -> partitionOf(id.toString()) == partition }
    }

    /**
     * The partition [key] goes to, by the same hash as the producer's, and the log's, so a key's
     * commands and events share a partition number
     */
    private fun partitionOf(key: String): Int = Utils.toPositive(Utils.murmur2(key.toByteArray())) % partitions

    /**
     * Finds every count an aggregate's tasks keep, in this node's copy.
     *
     * @param spec the aggregate's spec
     * @return each count by name, leaving out any with none in it
     */
    internal fun findCounts(spec: AggregateSpec<*, *>): Map<String, Int> =
        stateOf(spec.name).range(StateKeys.countOf(""), StateKeys.countOf("\uffff")).use { counts ->
            counts.asSequence().associate { count -> count.key.removePrefix(StateKeys.countOf("")) to String(count.value).toInt() }
        }

    /**
     * Finds the aggregates at places in a range of one of its lists, in this node's copy.
     *
     * @param spec the aggregate's spec
     * @param from the first place
     * @param to the last place
     * @param limit the most to find
     * @return the aggregates, in the order of their places
     */
    internal fun <S : Any> findBetween(spec: AggregateSpec<*, S>, from: String, to: String, limit: Int): List<S> {
        val keys = stateOf(spec.name).range(from, to).use { places ->
            places.asSequence().take(limit).map { place -> String(place.value) }.toList()
        }
        return keys.mapNotNull { key -> find(spec, key) }
    }

    /** This node's copy of [name]'s state topic */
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

    /** Stops running the topology on this node */
    override fun close() = runner.close()

    private companion object {
        /** How often a wait checks again */
        val CHECK_EVERY = 10.milliseconds

        /** How long a save took, from sending its command until this node's copy shows it */
        const val SAVES = "commerce.saves"

        /** How many dead letters are waiting, across every subscription */
        const val DEAD_LETTERS_WAITING = "commerce.dead.letters.waiting"

        /** How long a call to the payment processor took, from sending it until this node's copy shows its answer */
        const val PAYMENT_CALLS = "commerce.payment.calls"
    }
}
