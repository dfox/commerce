package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.avro.TestMessageAvro
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.TestMessage
import io.dfox.commerce.infrastructure.messaging.TopicSpec
import io.dfox.commerce.service.now
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * A test's own logs on the shared broker, under a prefix of their own. Each topic is made the
 * first time it's asked for, with [partitions] partitions, so a test waits only for the topics it
 * uses, and asking again gives the same log. A record that fails is tried again after
 * [retryDelay], up to [maxAttempts] times, by [clock]. Closing it closes every log and the
 * connection they share.
 */
class TestLogs(
    partitions: Int = PARTITIONS,
    private val retryDelay: Duration = 200.milliseconds,
    private val maxAttempts: Int = 10,
    private val clock: () -> Instant = ::now
) : AutoCloseable {

    /** Where the logs are, for anything else that reads the same topics, such as a Kafka Streams topology */
    val config: KafkaConfig = KafkaTestServer.config().copy(partitions = partitions)

    private val connection = KafkaConnection(config)

    private val logs = ConcurrentHashMap<String, KafkaEventLog<*>>()

    /** The log of [spec], one of the application's topics, such as the carts */
    fun <E : Any> log(spec: TopicSpec<E>): EventLog<E> = open(spec) { KafkaTopics.mappingOf(spec) }

    /** A log of [TestMessage]s named [name], for a test of how logs are used rather than what's in them */
    fun messages(name: String): EventLog<TestMessage> = open(TestMessage.spec(name)) { TestMessageAvro }

    @Suppress("UNCHECKED_CAST")
    private fun <E : Any> open(spec: TopicSpec<E>, mapping: () -> AvroMapping<E>): EventLog<E> =
        logs.computeIfAbsent(spec.name) {
            connection.createTopic(connection.topicName(spec.name))
            KafkaEventLog(spec, mapping(), connection, retryDelay = retryDelay, maxAttempts = maxAttempts, clock = clock)
        } as EventLog<E>

    override fun close() {
        logs.values.forEach { it.close() }
        connection.close()
    }

    private companion object {
        // Enough that keys can land in different partitions, as some tests need, and few enough to make quickly
        const val PARTITIONS = 2
    }
}
