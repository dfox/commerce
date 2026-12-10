package io.dfox.commerce.infrastructure.messaging.kafka

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Tags
import io.micrometer.core.instrument.binder.kafka.KafkaStreamsMetrics
import org.apache.kafka.clients.admin.Admin
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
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
import org.apache.kafka.streams.CloseOptions
import org.apache.kafka.streams.KafkaStreams
import org.apache.kafka.streams.StoreQueryParameters
import org.apache.kafka.streams.StreamsConfig
import org.apache.kafka.streams.Topology
import org.apache.kafka.streams.state.QueryableStoreTypes
import org.apache.kafka.streams.state.ReadOnlyKeyValueStore
import java.nio.file.Path
import java.time.Duration as JavaDuration
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs the aggregates' topology on Kafka Streams, as each node does. Every node runs the same
 * application, and Streams shares its tasks out between them, as it does its partitions. A command
 * goes to the partition its key goes to, and every node reads the replies topic and hands each
 * reply to whichever of its commands is waiting for it.
 *
 * @param config where the broker is, and how topics are named and made
 * @param stateDirectory where Kafka Streams keeps its stores on this node
 * @param waitLimit how long a command waits for its reply, and starting waits for topics to show
 * @param topology the topology
 * @param names the aggregates whose commands and state topics are made before it starts
 * @param meters where Kafka Streams' own metrics go, such as each task's lag and how long its
 * commits take
 */
internal class KafkaCommandRunner(
    private val config: KafkaConfig,
    private val stateDirectory: Path,
    private val waitLimit: Duration,
    private val topology: Topology,
    private val names: List<String>,
    private val meters: MeterRegistry
) : CommandRunner {

    private val admin = Admin.create(mapOf(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers))

    /** The producer commands go with, to their aggregate's partition, as its events do, by the same hash of the key */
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

    /**
     * The consumer of replies, reading only what a committed transaction wrote, so a reply always
     * comes after what it replies to.
     */
    private val replies = KafkaConsumer(
        mapOf(
            ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
            ConsumerConfig.ISOLATION_LEVEL_CONFIG to "read_committed"
        ),
        StringDeserializer(),
        ByteArrayDeserializer()
    )

    /** Each command waiting for its reply, by its request */
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<CommandReply>>()

    private var streams: KafkaStreams? = null

    private var streamsMetrics: KafkaStreamsMetrics? = null

    /**
     * Makes the topics the commands need, starts reading replies from now on, and starts the
     * topology, waiting until it runs. The replies are read in [scope].
     */
    override suspend fun start(scope: CoroutineScope) {
        withContext(Dispatchers.IO) {
            createTopics(
                names.flatMap { name ->
                    listOf(
                        NewTopic(AggregatesTopology.commandsTopic(config.prefix, name), config.partitions, config.replicationFactor),
                        NewTopic(AggregatesTopology.stateTopic(config.prefix, name), 1, config.replicationFactor).configs(COMPACTED)
                    )
                } + NewTopic(AggregatesTopology.repliesTopic(config.prefix), 1, config.replicationFactor).configs(REPLIES_RETENTION)
            )
            // From the end, before any command is sent, so no reply to this node can come before it
            val partition = TopicPartition(AggregatesTopology.repliesTopic(config.prefix), 0)
            replies.assign(listOf(partition))
            replies.seekToEnd(listOf(partition))
            val _ = replies.position(partition)
        }
        val _ = scope.launch(Dispatchers.IO.limitedParallelism(1)) { readReplies() }
        val started = withContext(Dispatchers.IO) { KafkaStreams(topology, properties()).also { it.start() } }
        streams = started
        streamsMetrics = KafkaStreamsMetrics(started, Tags.of(CLIENT_TAG, "aggregates")).also { it.bindTo(meters) }
        val deadline = System.nanoTime() + START_LIMIT.inWholeNanoseconds
        while (started.state() != KafkaStreams.State.RUNNING) {
            when {
                started.state() == KafkaStreams.State.ERROR || started.state() == KafkaStreams.State.NOT_RUNNING ->
                    throw IllegalStateException("The aggregates stopped")
                System.nanoTime() > deadline -> throw IllegalStateException("Waited $START_LIMIT for the aggregates to run")
            }
            delay(CHECK_EVERY)
        }
    }

    override suspend fun send(name: String, key: String, value: ByteArray, headers: List<Pair<String, String>>): CommandReply {
        val request = Uuid.random().toString()
        val reply = CompletableDeferred<CommandReply>()
        waiting[request] = reply
        try {
            val written = RecordHeaders().add(AggregatesTopology.REQUEST_HEADER, request.toByteArray())
            headers.forEach { (header, text) -> val _ = written.add(header, text.toByteArray()) }
            val command = ProducerRecord(AggregatesTopology.commandsTopic(config.prefix, name), null, key, value, written)
            withContext(Dispatchers.IO) { val _ = producer.send(command).get() }
            // A timeout is a cancellation, which every loop passes on as being stopped, so one late
            // reply would end the subscription that waited for it
            return withTimeoutOrNull(waitLimit) { reply.await() }
                ?: throw IllegalStateException("No reply to a command for $name $key within $waitLimit")
        } finally {
            val _ = waiting.remove(request)
        }
    }

    /**
     * Reads this node's copy, allowing stale reads, so a node reads its copy even while Streams
     * moves tasks between nodes.
     */
    override fun stateOf(name: String): ReadOnlyKeyValueStore<String, ByteArray> =
        checkNotNull(streams) { "The aggregates haven't started" }.store(
            StoreQueryParameters.fromNameAndType(AggregatesTopology.stateStore(name), QueryableStoreTypes.keyValueStore<String, ByteArray>())
                .enableStaleStores()
        )

    /**
     * Hands each reply to the command waiting for it, if it's on this node, until the node stops.
     * Every save on the node waits on this loop, so it carries on past a poll that fails, after a
     * pause. Nothing here can report it, but a save that waits meanwhile fails on its own, which
     * its caller reports.
     */
    private suspend fun readReplies() {
        try {
            while (currentCoroutineContext().isActive) {
                try {
                    replies.poll(POLL_WAIT).forEach { record -> hand(record) }
                } catch (e: WakeupException) {
                    throw e
                } catch (_: Exception) {
                    delay(FAILED_POLL_PAUSE)
                }
            }
        } catch (_: WakeupException) {
            // Closing wakes the consumer, which is how it stops
        } finally {
            replies.close()
        }
    }

    /** Hands [record] to the command waiting for it, or fails the command with why it can't be read */
    private fun hand(record: ConsumerRecord<String, ByteArray>) {
        val command = waiting[record.key()] ?: return
        val _ = try {
            command.complete(CommandReply.parse(String(record.value())))
        } catch (e: Exception) {
            command.completeExceptionally(IllegalStateException("The reply to a command can't be read: ${e.message}", e))
        }
    }

    /** Makes each of [topics] that isn't there, in one request, and waits until a consumer can see them all */
    private fun createTopics(topics: List<NewTopic>) {
        admin.createTopics(topics).values().values.forEach { created ->
            try {
                created.get()
            } catch (e: ExecutionException) {
                if (e.cause !is TopicExistsException) {
                    throw e
                }
            }
        }
        KafkaConsumer(mapOf(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers), StringDeserializer(), ByteArrayDeserializer())
            .use { consumer ->
                val deadline = System.nanoTime() + waitLimit.inWholeNanoseconds
                topics.forEach { topic ->
                    while (consumer.partitionsFor(topic.name()).isNullOrEmpty()) {
                        if (System.nanoTime() > deadline) {
                            throw IllegalStateException("Waited $waitLimit for ${topic.name()} to show")
                        }
                        Thread.sleep(CHECK_EVERY.inWholeMilliseconds)
                    }
                }
            }
    }

    /** Kafka Streams' settings for the aggregates */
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

    private val closed = AtomicBoolean()

    /**
     * Stops Kafka Streams, leaving the group, which hands this node's tasks on at once, where Streams
     * would otherwise wait for the session to time out, as it does to save a rebalance on a quick
     * restart
     */
    override fun close() {
        if (closed.getAndSet(true)) {
            return
        }
        streamsMetrics?.close()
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

        // Long enough not to spin on a broker that's down, short against a save's wait for its reply
        val FAILED_POLL_PAUSE = 1.seconds
        val POLL_WAIT: JavaDuration = JavaDuration.ofMillis(100)
        val CLOSE_WAIT: JavaDuration = JavaDuration.ofSeconds(30)
    }
}
