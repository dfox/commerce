package io.dfox.commerce.infrastructure.messaging.kafka

import kotlinx.coroutines.suspendCancellableCoroutine
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import org.apache.kafka.clients.admin.Admin
import org.apache.kafka.clients.admin.AlterConfigOp
import org.apache.kafka.clients.admin.ConfigEntry
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.CooperativeStickyAssignor
import org.apache.kafka.clients.consumer.GroupProtocol
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.clients.producer.RecordMetadata
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.config.ConfigResource
import org.apache.kafka.common.errors.TopicExistsException
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What every log on one broker shares: a producer, an admin client, and how to make consumers.
 * Records travel as bytes, and each log turns them into events itself, so that one that can't be
 * read still reaches its consumer as a failure to decode rather than an exception inside Kafka's
 * client.
 *
 * @param config where the broker is, and how topics are named and made
 * @property meters where its clients' metrics go, which records nothing unless a node hands in a
 * registry, as tests needn't
 */
internal class KafkaConnection(
    private val config: KafkaConfig,
    val meters: MeterRegistry = CompositeMeterRegistry()
) : AutoCloseable {

    /** How many partitions every topic has, which opening the topics checks */
    val partitionCount: Int
        get() = config.partitions

    /** The client that makes, configures and deletes topics and groups */
    val admin: Admin = Admin.create(mapOf(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers))

    /**
     * The producer every log sends with: idempotent and waiting for every replica, so a record is only
     * counted as saved once it's safe, and a retry never writes it twice
     */
    private val producer = KafkaProducer(
        mapOf(
            ProducerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
            ProducerConfig.ACKS_CONFIG to "all",
            ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG to true,
            // A save waits for its record, and a checkout makes a dozen saves one after another, so
            // Kafka's default 5 ms wait for a fuller batch adds up. Not waiting at all sent so many
            // small requests under load that the subscriptions fell further behind, and 1 ms didn't.
            ProducerConfig.LINGER_MS_CONFIG to 1
        ),
        StringSerializer(),
        ByteArraySerializer()
    )

    /**
     * Names a topic as the broker knows it.
     *
     * @param name the topic's own name, such as "sales"
     * @return its name on the broker, such as "commerce.sales"
     */
    fun topicName(name: String): String = config.prefix + name

    /**
     * Names a consumer group as the broker knows it.
     *
     * @param group the group's own name
     * @return its name on the broker
     */
    fun groupId(group: String): String = config.prefix + group

    /**
     * Makes a consumer that commits only when told to, where a group with nothing committed starts at
     * the beginning. It reads only committed records, since Kafka Streams writes in transactions. A
     * rebalance moves only the partitions that have to move, so a node keeps the rest while another
     * joins or leaves.
     *
     * @param group the group it's in, or null for none, as following needs
     * @return the consumer
     */
    fun consumer(group: String?): KafkaConsumer<String, ByteArray> =
        KafkaConsumer(
            buildMap {
                put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, config.bootstrapServers)
                put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false)
                put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest")
                put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed")
                put(ConsumerConfig.PARTITION_ASSIGNMENT_STRATEGY_CONFIG, CooperativeStickyAssignor::class.java.name)
                put(ConsumerConfig.SESSION_TIMEOUT_MS_CONFIG, GROUP_SESSION.inWholeMilliseconds.toInt())
                put(ConsumerConfig.HEARTBEAT_INTERVAL_MS_CONFIG, GROUP_HEARTBEAT.inWholeMilliseconds.toInt())
                group?.let { put(ConsumerConfig.GROUP_ID_CONFIG, groupId(it)) }
            },
            StringDeserializer(),
            ByteArrayDeserializer()
        )

    /**
     * Makes a consumer in no group, for reading up to an end it has already looked up. As a poll
     * returns records, the consumer sends its next fetch, so the poll that reaches the end leaves a fetch
     * for records that aren't there yet. The broker answers one connection's requests in turn, so the
     * next read's request for the end would wait behind it for as long as the broker holds it, which is
     * why the broker is asked not to hold fetches at all.
     *
     * @return the consumer
     */
    fun reader(): KafkaConsumer<String, ByteArray> =
        KafkaConsumer(
            mapOf(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG to false,
                ConsumerConfig.ISOLATION_LEVEL_CONFIG to "read_committed",
                ConsumerConfig.FETCH_MAX_WAIT_MS_CONFIG to 0
            ),
            StringDeserializer(),
            ByteArrayDeserializer()
        )

    /**
     * Makes a consumer that only takes part in a group, which hands out the partitions of a topic
     * between nodes, so it commits nothing. A rebalance moves only the partitions that have to move, so a
     * node keeps the rest while another joins or leaves.
     *
     * @param group the group
     * @return the consumer
     */
    fun groupMemberConsumer(group: String): KafkaConsumer<String, ByteArray> =
        KafkaConsumer(
            mapOf(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
                ConsumerConfig.GROUP_ID_CONFIG to groupId(group),
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG to false,
                ConsumerConfig.GROUP_PROTOCOL_CONFIG to GroupProtocol.CLASSIC.name.lowercase(),
                ConsumerConfig.PARTITION_ASSIGNMENT_STRATEGY_CONFIG to CooperativeStickyAssignor::class.java.name,
                ConsumerConfig.SESSION_TIMEOUT_MS_CONFIG to GROUP_SESSION.inWholeMilliseconds.toInt(),
                ConsumerConfig.HEARTBEAT_INTERVAL_MS_CONFIG to GROUP_HEARTBEAT.inWholeMilliseconds.toInt()
            ),
            StringDeserializer(),
            ByteArrayDeserializer()
        )

    /**
     * Sends a record, and returns once the broker has it.
     *
     * @param record the record
     * @return where the broker put it
     * @throws Exception whatever the producer gives if the broker refused it
     */
    @IgnorableReturnValue
    suspend fun send(record: ProducerRecord<String, ByteArray>): RecordMetadata =
        suspendCancellableCoroutine { continuation ->
            val _ = producer.send(record) { metadata, error ->
                if (error == null) {
                    continuation.resume(metadata)
                }
                else {
                    continuation.resumeWithException(error)
                }
            }
        }

    /**
     * Lists a topic's partitions. A topic that was only just made can take a moment to be described,
     * so that's retried until a timeout.
     *
     * @param topic the topic, which must exist
     * @param timeout how long to keep trying
     * @return every partition of the topic
     */
    fun partitionsOf(topic: String, timeout: Duration = 30.seconds): List<TopicPartition> {
        val deadline = System.nanoTime() + timeout.inWholeNanoseconds
        while (true) {
            try {
                return admin.describeTopics(listOf(topic)).allTopicNames().get().getValue(topic).partitions()
                    .map { TopicPartition(topic, it.partition()) }
            } catch (e: ExecutionException) {
                if (e.cause !is UnknownTopicOrPartitionException || System.nanoTime() > deadline) {
                    throw e
                }
                Thread.sleep(CREATE_RETRY.inWholeMilliseconds)
            }
        }
    }

    /**
     * Makes a topic unless it's there already. Just after a reset, the broker may still be deleting a
     * topic of the same name, so making it is retried until a timeout.
     *
     * @param topic the topic's name on the broker
     * @param configs its settings, such as how long it keeps records
     * @param timeout how long to keep trying
     * @param partitions how many partitions it has
     * @throws IllegalStateException if a topic of the same name is still being deleted at the timeout
     */
    fun createTopic(topic: String, configs: Map<String, String> = emptyMap(), timeout: Duration = 30.seconds, partitions: Int = config.partitions) {
        val newTopic = NewTopic(topic, partitions, config.replicationFactor).configs(configs)
        val deadline = System.nanoTime() + timeout.inWholeNanoseconds
        while (true) {
            try {
                admin.createTopics(listOf(newTopic)).all().get()
                return
            } catch (e: ExecutionException) {
                if (e.cause !is TopicExistsException) {
                    throw e
                }
                // A topic that's being deleted is no longer listed, but can't be made yet
                if (topic in admin.listTopics().names().get()) {
                    return
                }
                if (System.nanoTime() > deadline) {
                    throw IllegalStateException("$topic was still being deleted after $timeout", e)
                }
                Thread.sleep(CREATE_RETRY.inWholeMilliseconds)
            }
        }
    }

    /**
     * Sets a topic's settings, whether it was just made or not.
     *
     * @param topic the topic's name on the broker
     * @param configs the settings, such as how long it keeps records
     */
    fun configureTopic(topic: String, configs: Map<String, String>) {
        val resource = ConfigResource(ConfigResource.Type.TOPIC, topic)
        val changes = configs.map { (name, value) -> AlterConfigOp(ConfigEntry(name, value), AlterConfigOp.OpType.SET) }
        admin.incrementalAlterConfigs(mapOf(resource to changes)).all().get()
    }

    /**
     * Deletes every topic and consumer group under the prefix, and waits until they're gone.
     *
     * @param timeout how long to wait for the topics to go
     * @throws IllegalStateException if they're still being deleted at the timeout
     */
    fun reset(timeout: Duration = 30.seconds) {
        val topics = admin.listTopics().names().get().filter { it.startsWith(config.prefix) }
        if (topics.isNotEmpty()) {
            admin.deleteTopics(topics).all().get()
        }
        // The broker accepts a deletion before it's done, and a topic still listed would be kept
        // rather than made again, with what it held
        val deadline = System.nanoTime() + timeout.inWholeNanoseconds
        while (admin.listTopics().names().get().any { it in topics }) {
            if (System.nanoTime() > deadline) {
                throw IllegalStateException("The topics under ${config.prefix} were still being deleted after $timeout")
            }
            Thread.sleep(CREATE_RETRY.inWholeMilliseconds)
        }
        val groups = admin.listGroups().all().get().map { it.groupId() }.filter { it.startsWith(config.prefix) }
        if (groups.isNotEmpty()) {
            admin.deleteConsumerGroups(groups).all().get()
        }
    }

    /** Closes the producer and the admin client */
    override fun close() {
        producer.close()
        admin.close()
    }

    /** The names and timings every connection shares */
    companion object {
        /** The topic, of one partition, and group that pick the node that sweeps */
        const val SWEEPER = "sweeper"

        /** How long to wait before trying to make or find a topic again */
        private val CREATE_RETRY = 200.milliseconds

        /**
         * A node that crashes keeps its partitions of every group until its session runs out, and
         * nothing in them is handled until then. Kafka's default of 45 seconds is far longer than
         * that should take, so a crash is noticed after 10. The broker refuses a session shorter
         * than 6 seconds, and a heartbeat should come at least 3 times in one.
         */
        private val GROUP_SESSION = 10.seconds
        private val GROUP_HEARTBEAT = 3.seconds
    }
}
