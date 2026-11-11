package io.dfox.commerce.infrastructure.messaging.kafka

import kotlinx.coroutines.suspendCancellableCoroutine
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
 * Records travel as bytes, and each log turns them into events itself, so that one
 * that can't be read still reaches its consumer as a failure to decode rather than an exception
 * inside Kafka's client.
 */
internal class KafkaConnection(private val config: KafkaConfig) : AutoCloseable {

    val admin: Admin = Admin.create(mapOf(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers))

    // Idempotent and waiting for every replica, so a relay only marks an event sent once it's safe
    private val producer = KafkaProducer(
        mapOf(
            ProducerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
            ProducerConfig.ACKS_CONFIG to "all",
            ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG to true
        ),
        StringSerializer(),
        ByteArraySerializer()
    )

    /**
     * A producer for the transactions of the node that owns [stream]. Its ID is the stream's, so
     * the next owner's producer fences off this one's, and the broker refuses any transaction this
     * one tries after that, such as from a node that was paused while its stream moved.
     */
    fun transactionalProducer(stream: String): KafkaProducer<String, ByteArray> =
        KafkaProducer(
            mapOf(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
                ProducerConfig.TRANSACTIONAL_ID_CONFIG to "${config.prefix}writer-$stream"
            ),
            StringSerializer(),
            ByteArraySerializer()
        ).apply { initTransactions() }

    /** The broker's name for [name], such as "commerce.sales" */
    fun topicName(name: String): String = config.prefix + name

    /** The broker's name for consumer group [group] */
    fun groupId(group: String): String = config.prefix + group

    /**
     * A consumer in [group], or in none if it's null, as following needs.
     * It commits only when told to, and a group with nothing committed starts at the beginning.
     * It reads only committed records, so it sees all of a transaction or none of it.
     */
    fun consumer(group: String?): KafkaConsumer<String, ByteArray> =
        KafkaConsumer(
            buildMap {
                put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, config.bootstrapServers)
                put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false)
                put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest")
                put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed")
                group?.let { put(ConsumerConfig.GROUP_ID_CONFIG, groupId(it)) }
            },
            StringDeserializer(),
            ByteArrayDeserializer()
        )

    /**
     * A consumer in no group, for reading up to an end it has already looked up. Asking for the
     * end again waits behind any fetch the broker is holding for this consumer, as the broker
     * answers one connection's requests in turn, so it asks the broker to hold fetches only a
     * moment, rather than the half second it would until records come.
     */
    fun reader(): KafkaConsumer<String, ByteArray> =
        KafkaConsumer(
            mapOf(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG to false,
                ConsumerConfig.ISOLATION_LEVEL_CONFIG to "read_committed",
                ConsumerConfig.FETCH_MAX_WAIT_MS_CONFIG to READER_FETCH_WAIT.inWholeMilliseconds.toInt()
            ),
            StringDeserializer(),
            ByteArrayDeserializer()
        )

    /**
     * A consumer in the group that hands out ownership of the partitions. It commits nothing, since
     * it only takes part in the group. A rebalance moves only the partitions that have to move, so
     * a node keeps the rest while another joins or leaves.
     */
    fun ownershipConsumer(): KafkaConsumer<String, ByteArray> =
        KafkaConsumer(
            mapOf(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
                ConsumerConfig.GROUP_ID_CONFIG to groupId(OWNERSHIP),
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG to false,
                ConsumerConfig.GROUP_PROTOCOL_CONFIG to GroupProtocol.CLASSIC.name.lowercase(),
                ConsumerConfig.PARTITION_ASSIGNMENT_STRATEGY_CONFIG to CooperativeStickyAssignor::class.java.name,
                // A node that crashes keeps its partitions until its session runs out, and every
                // save and read of them fails until then. Kafka's default of 45 seconds is far
                // longer than a request waits for an owner, so a crash is noticed after 10.
                ConsumerConfig.SESSION_TIMEOUT_MS_CONFIG to OWNERSHIP_SESSION.inWholeMilliseconds.toInt(),
                ConsumerConfig.HEARTBEAT_INTERVAL_MS_CONFIG to OWNERSHIP_HEARTBEAT.inWholeMilliseconds.toInt()
            ),
            StringDeserializer(),
            ByteArrayDeserializer()
        )

    /** Returns once the broker has [record], or throws if it refused it */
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
     * Every partition of [topic], which must exist. A topic that was only just made can take a
     * moment to be described, so that's retried until [timeout].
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
     * Makes [topic] unless it's there already. Just after a reset, the broker may still be deleting
     * a topic of the same name, so making it is retried until [timeout].
     */
    fun createTopic(topic: String, configs: Map<String, String> = emptyMap(), timeout: Duration = 30.seconds) {
        val newTopic = NewTopic(topic, config.partitions, config.replicationFactor).configs(configs)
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

    /** Sets [configs] on [topic], such as how long it keeps records, whether it was just made or not */
    fun configureTopic(topic: String, configs: Map<String, String>) {
        val resource = ConfigResource(ConfigResource.Type.TOPIC, topic)
        val changes = configs.map { (name, value) -> AlterConfigOp(ConfigEntry(name, value), AlterConfigOp.OpType.SET) }
        admin.incrementalAlterConfigs(mapOf(resource to changes)).all().get()
    }

    /** Deletes every topic and consumer group under the prefix, and waits until they're gone */
    fun reset() {
        val topics = admin.listTopics().names().get().filter { it.startsWith(config.prefix) }
        if (topics.isNotEmpty()) {
            admin.deleteTopics(topics).all().get()
        }
        val groups = admin.listGroups().all().get().map { it.groupId() }.filter { it.startsWith(config.prefix) }
        if (groups.isNotEmpty()) {
            admin.deleteConsumerGroups(groups).all().get()
        }
    }

    override fun close() {
        producer.close()
        admin.close()
    }

    companion object {
        /** The topic and group that hand out ownership of the partitions, which holds no records */
        const val OWNERSHIP = "ownership"

        private val CREATE_RETRY = 200.milliseconds

        private val READER_FETCH_WAIT = 10.milliseconds

        /** The broker refuses a session shorter than 6 seconds, and a heartbeat should come at least 3 times in one */
        private val OWNERSHIP_SESSION = 10.seconds
        private val OWNERSHIP_HEARTBEAT = 3.seconds
    }
}
