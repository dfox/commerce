package io.dfox.commerce.infrastructure.messaging.kafka

import kotlinx.coroutines.suspendCancellableCoroutine
import org.apache.kafka.clients.admin.Admin
import org.apache.kafka.clients.admin.AlterConfigOp
import org.apache.kafka.clients.admin.ConfigEntry
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.clients.producer.RecordMetadata
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.config.ConfigResource
import org.apache.kafka.common.errors.TopicExistsException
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
     * A producer for transactions. Its ID is the application's, so a second copy of the
     * application that starts one fences off this one's, which a broker requires of a transaction.
     */
    fun transactionalProducer(): KafkaProducer<String, ByteArray> =
        KafkaProducer(
            mapOf(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
                ProducerConfig.TRANSACTIONAL_ID_CONFIG to "${config.prefix}writer"
            ),
            StringSerializer(),
            ByteArraySerializer()
        ).apply { initTransactions() }

    /** The broker's name for [name], such as "commerce.sales" */
    fun topicName(name: String): String = config.prefix + name

    /** The broker's name for consumer group [group] */
    fun groupId(group: String): String = config.prefix + group

    /**
     * A consumer in [group], or in none if it's null, as reading everything or following needs.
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

    /** Every partition of [topic], which must exist */
    fun partitionsOf(topic: String): List<TopicPartition> =
        admin.describeTopics(listOf(topic)).allTopicNames().get().getValue(topic).partitions()
            .map { TopicPartition(topic, it.partition()) }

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

    private companion object {
        val CREATE_RETRY = 200.milliseconds
    }
}
