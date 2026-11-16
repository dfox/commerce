package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.avro.TestMessageAvro
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.TestMessage
import io.dfox.commerce.infrastructure.messaging.TopicSpec
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.service.reporting.ProductSalesReport
import io.dfox.commerce.service.now
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.header.internals.RecordHeader
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.apache.kafka.common.serialization.StringSerializer
import org.apache.kafka.streams.state.Stores
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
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

    // Publishes what driven aggregates write to the test's topics, as Streams would on the broker
    private val publisher = lazy {
        KafkaProducer(mapOf(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers), StringSerializer(), ByteArraySerializer())
    }

    // The topics made for driven aggregates, which may be ones no log was asked for
    private val made = ConcurrentHashMap.newKeySet<String>()

    private val driven = CopyOnWriteArrayList<StreamsAggregates>()

    /**
     * Aggregates saved through the topology a node runs, in-process, as [DrivenCommandRunner]
     * runs it, with their events and what they publish going to these logs' topics. Times are
     * read from [clock]. They're closed with the logs, and need no starting.
     */
    fun aggregates(clock: () -> Instant = this.clock): StreamsAggregates =
        // In memory, since a test's stores last no longer than it does, and opening one on disk is slow
        StreamsAggregates(config.prefix, config.partitions, waitLimit = 10.seconds, clock, Stores::inMemoryKeyValueStore) { topology, _ ->
            DrivenCommandRunner(config.prefix, topology, clock) { topic, key, value, headers ->
                if (made.add(topic)) {
                    connection.createTopic(topic)
                }
                val record = ProducerRecord(topic, null, key, value, RecordHeaders(headers.map { (name, header) -> RecordHeader(name, header) }))
                val _ = publisher.value.send(record).get()
            }
        }.also { driven.add(it) }

    private val reports = CopyOnWriteArrayList<DrivenProductSalesReport>()

    /**
     * The sales report a node keeps on Kafka Streams, run in-process, reading these logs' sales,
     * as [DrivenProductSalesReport] does. It's closed with the logs.
     */
    fun salesReport(): ProductSalesReport = DrivenProductSalesReport(log(TopicSpecs.sales)).also { reports.add(it) }

    override fun close() {
        driven.forEach { it.close() }
        reports.forEach { it.close() }
        logs.values.forEach { it.close() }
        if (publisher.isInitialized()) {
            publisher.value.close()
        }
        connection.close()
    }

    private companion object {
        // Enough that keys can land in different partitions, as some tests need, and few enough to make quickly
        const val PARTITIONS = 2
    }
}
