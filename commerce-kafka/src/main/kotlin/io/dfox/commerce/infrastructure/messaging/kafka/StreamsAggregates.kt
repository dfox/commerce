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
import org.apache.kafka.clients.admin.Admin
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.config.TopicConfig
import org.apache.kafka.common.errors.TopicExistsException
import org.apache.kafka.common.errors.WakeupException
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import org.apache.kafka.common.utils.Utils
import org.apache.kafka.streams.CloseOptions
import org.apache.kafka.streams.KafkaStreams
import org.apache.kafka.streams.StoreQueryParameters
import org.apache.kafka.streams.StreamsConfig
import org.apache.kafka.streams.state.QueryableStoreTypes
import org.apache.kafka.streams.state.ReadOnlyKeyValueStore
import java.nio.file.Path
import java.time.Duration as JavaDuration
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * The aggregates whose saves go through Kafka Streams as commands, as each node runs them. Every
 * node runs the same application, [AggregatesTopology], and Streams shares its tasks out between
 * them, as it does its partitions. A save on any node sends its command to the partition its
 * aggregate's key goes to, and waits for the reply, which every node reads from the replies topic
 * and hands to whichever of its saves is waiting for it. A save then waits until this node's copy
 * of the aggregate shows it, so a read straight after it sees the change, as it would have from
 * the store.
 */
class StreamsAggregates(
    private val config: KafkaConfig,
    private val stateDirectory: Path = createTempDirectory("commerce-aggregates"),
    private val waitLimit: Duration = 30.seconds,
    private val clock: () -> Instant = ::now
) : AutoCloseable {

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

    private val admin = Admin.create(mapOf(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers))

    // Commands go to their aggregate's partition, as its events do, by the same hash of the key
    private val producer = KafkaProducer(
        mapOf(
            ProducerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
            ProducerConfig.ACKS_CONFIG to "all",
            ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG to true,
            ProducerConfig.LINGER_MS_CONFIG to 0
        ),
        StringSerializer(),
        ByteArraySerializer()
    )

    // Only what a committed transaction wrote, so a reply always comes after what it replies to
    private val replies = KafkaConsumer(
        mapOf(
            ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
            ConsumerConfig.ISOLATION_LEVEL_CONFIG to "read_committed"
        ),
        StringDeserializer(),
        ByteArrayDeserializer()
    )

    // Each save waiting for its reply, by its request
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<CommandReply>>()

    private var streams: KafkaStreams? = null

    /**
     * Makes the topics the commands need, starts reading replies from now on, and starts the
     * topology, waiting until it runs, so that the node's saves can be answered. The replies are
     * read in [scope].
     */
    suspend fun start(scope: CoroutineScope) {
        withContext(Dispatchers.IO) {
            ((specs + commands.map { it.aggregate }).map { it.name } + PaymentCallsTopology.name).forEach { name ->
                createTopic(AggregatesTopology.commandsTopic(config.prefix, name), config.partitions, emptyMap())
                createTopic(AggregatesTopology.stateTopic(config.prefix, name), 1, COMPACTED)
            }
            createTopic(AggregatesTopology.repliesTopic(config.prefix), 1, REPLIES_RETENTION)
            // From the end, before any command is sent, so no reply to this node can come before it
            val partition = TopicPartition(AggregatesTopology.repliesTopic(config.prefix), 0)
            replies.assign(listOf(partition))
            replies.seekToEnd(listOf(partition))
            val _ = replies.position(partition)
        }
        val _ = scope.launch(Dispatchers.IO.limitedParallelism(1)) { readReplies() }
        val started = withContext(Dispatchers.IO) {
            KafkaStreams(AggregatesTopology.build(config.prefix, specs, commands) { builder ->
                PaymentCallsTopology.add(builder, config.prefix, rules, clock)
            }, properties()).also { it.start() }
        }
        streams = started
        await("the aggregates to run", START_LIMIT) {
            when (started.state()) {
                KafkaStreams.State.RUNNING -> true
                KafkaStreams.State.ERROR, KafkaStreams.State.NOT_RUNNING -> throw IllegalStateException("The aggregates stopped")
                else -> false
            }
        }
    }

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
    private suspend fun send(name: String, key: String, value: ByteArray, vararg headers: Pair<String, String>): CommandReply {
        val request = Uuid.random().toString()
        val reply = CompletableDeferred<CommandReply>()
        waiting[request] = reply
        try {
            val written = RecordHeaders().add(AggregatesTopology.REQUEST_HEADER, request.toByteArray())
            headers.forEach { (name, header) -> val _ = written.add(name, header.toByteArray()) }
            val command = ProducerRecord(AggregatesTopology.commandsTopic(config.prefix, name), null, key, value, written)
            withContext(Dispatchers.IO) { val _ = producer.send(command).get() }
            return withTimeout(waitLimit) { reply.await() }
        } finally {
            val _ = waiting.remove(request)
        }
    }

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
    private fun partitionOf(key: String): Int = Utils.toPositive(Utils.murmur2(key.toByteArray())) % config.partitions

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

    // Stale reads are allowed, so a node reads its copy even while Streams moves tasks between nodes
    private fun stateOf(name: String): ReadOnlyKeyValueStore<String, ByteArray> =
        checkNotNull(streams) { "The aggregates haven't started" }.store(
            StoreQueryParameters.fromNameAndType(AggregatesTopology.stateStore(name), QueryableStoreTypes.keyValueStore<String, ByteArray>())
                .enableStaleStores()
        )

    /** Hands each reply to the save waiting for it, if it's on this node, until the node stops */
    private suspend fun readReplies() {
        try {
            while (currentCoroutineContext().isActive) {
                replies.poll(POLL_WAIT).forEach { record ->
                    val _ = waiting[record.key()]?.complete(CommandReply.parse(String(record.value())))
                }
            }
        } catch (_: WakeupException) {
            // Closing wakes the consumer, which is how it stops
        } finally {
            replies.close()
        }
    }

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

    /** Makes [topic] with [partitions] and [configs], unless it's there, and waits until a consumer can see it */
    private fun createTopic(topic: String, partitions: Int, configs: Map<String, String>) {
        try {
            admin.createTopics(listOf(NewTopic(topic, partitions, config.replicationFactor).configs(configs))).all().get()
        } catch (e: ExecutionException) {
            if (e.cause !is TopicExistsException) {
                throw e
            }
        }
        KafkaConsumer(mapOf(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers), StringDeserializer(), ByteArrayDeserializer())
            .use { consumer ->
                val deadline = System.nanoTime() + waitLimit.inWholeNanoseconds
                while (consumer.partitionsFor(topic).isNullOrEmpty()) {
                    if (System.nanoTime() > deadline) {
                        throw IllegalStateException("Waited $waitLimit for $topic to show")
                    }
                    Thread.sleep(CHECK_EVERY.inWholeMilliseconds)
                }
            }
    }

    private fun properties(): Properties =
        Properties().apply {
            putAll(
                mapOf(
                    // Named with the prefix, so its topics and group go with the rest on a reset
                    StreamsConfig.APPLICATION_ID_CONFIG to "${config.prefix}aggregates",
                    StreamsConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
                    StreamsConfig.PROCESSING_GUARANTEE_CONFIG to StreamsConfig.EXACTLY_ONCE_V2,
                    // A save waits for its transaction to commit, so they commit often
                    StreamsConfig.COMMIT_INTERVAL_MS_CONFIG to COMMIT_INTERVAL.inWholeMilliseconds,
                    StreamsConfig.REPLICATION_FACTOR_CONFIG to config.replicationFactor.toInt(),
                    StreamsConfig.STATE_DIR_CONFIG to stateDirectory.toString(),
                    // A node that dies hands its tasks on as soon as it would hand its partitions on
                    StreamsConfig.consumerPrefix(ConsumerConfig.SESSION_TIMEOUT_MS_CONFIG) to SESSION_TIMEOUT.inWholeMilliseconds.toInt(),
                    StreamsConfig.consumerPrefix(ConsumerConfig.HEARTBEAT_INTERVAL_MS_CONFIG) to HEARTBEAT_INTERVAL.inWholeMilliseconds.toInt()
                )
            )
        }

    override fun close() {
        // Leaving the group hands this node's tasks on at once, where Streams would otherwise
        // wait for the session to time out, as it does to save a rebalance on a quick restart
        val _ = streams?.close(CloseOptions.groupMembershipOperation(CloseOptions.GroupMembershipOperation.LEAVE_GROUP).withTimeout(CLOSE_WAIT))
        replies.wakeup()
        producer.close()
        admin.close()
    }

    private companion object {
        val COMPACTED = mapOf(TopicConfig.CLEANUP_POLICY_CONFIG to TopicConfig.CLEANUP_POLICY_COMPACT)

        // A reply is read within moments of being written, or never
        val REPLIES_RETENTION = mapOf(TopicConfig.RETENTION_MS_CONFIG to 1.hours.inWholeMilliseconds.toString())

        // Starting takes a rebalance, and making each store's changelog, so far longer than a save
        val START_LIMIT = 2.minutes

        val COMMIT_INTERVAL = 10.milliseconds
        val SESSION_TIMEOUT = 10.seconds
        val HEARTBEAT_INTERVAL = 3.seconds
        val CHECK_EVERY = 10.milliseconds
        val POLL_WAIT: JavaDuration = JavaDuration.ofMillis(100)
        val CLOSE_WAIT: JavaDuration = JavaDuration.ofSeconds(30)
    }
}
