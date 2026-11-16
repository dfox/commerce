package io.dfox.commerce.infrastructure.messaging.kafka

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import org.apache.kafka.streams.StreamsConfig
import org.apache.kafka.streams.Topology
import org.apache.kafka.streams.TopologyTestDriver
import org.apache.kafka.streams.state.ReadOnlyKeyValueStore
import org.apache.kafka.streams.test.TestRecord
import java.util.Properties
import kotlin.io.path.createTempDirectory
import kotlin.time.Instant
import kotlin.time.toJavaInstant
import kotlin.uuid.Uuid

/**
 * Runs [topology] in-process with Kafka Streams' test driver, so a test saves through the same
 * processors a node does, without waiting a few seconds for Streams to start on the broker. Each
 * command is processed as it's sent, one at a time. What the topology writes to a state topic is
 * read back into the copy every node keeps, its reply is handed back, and everything else, the
 * events and what's published to other contexts, goes to the test's own topics through
 * [publish], before the command is answered, as a node's transaction is committed before its
 * reply is read. Transactions and rebalances are left to the tests that run Streams on the broker.
 */
internal class DrivenCommandRunner(
    private val prefix: String,
    topology: Topology,
    private val clock: () -> Instant,
    private val publish: (topic: String, key: String, value: ByteArray, headers: List<Pair<String, ByteArray>>) -> Unit
) : CommandRunner {

    private val applicationId = "${prefix}aggregates"

    private val driver = TopologyTestDriver(
        topology,
        Properties().apply {
            put(StreamsConfig.APPLICATION_ID_CONFIG, applicationId)
            put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "driven:9092")
            put(StreamsConfig.STATE_DIR_CONFIG, createTempDirectory("driven-aggregates").toString())
        }
    )

    // The driver handles one record at a time, as a task does
    private val driving = Mutex()

    override suspend fun start(scope: CoroutineScope) = Unit

    override suspend fun send(name: String, key: String, value: ByteArray, headers: List<Pair<String, String>>): CommandReply =
        driving.withLock {
            val request = Uuid.random().toString()
            val written = RecordHeaders().add(AggregatesTopology.REQUEST_HEADER, request.toByteArray())
            headers.forEach { (header, text) -> val _ = written.add(header, text.toByteArray()) }
            driver.createInputTopic(AggregatesTopology.commandsTopic(prefix, name), StringSerializer(), ByteArraySerializer())
                .pipeInput(TestRecord(key, value, written, clock().toJavaInstant()))
            passOn().getValue(request)
        }

    /** Passes on what the topology wrote, and gives the replies in it, by their requests */
    private fun passOn(): Map<String, CommandReply> {
        val replies = mutableMapOf<String, CommandReply>()
        // The stores' changelogs, named after the application, are Streams' own
        driver.producedTopicNames().filterNot { it.startsWith(applicationId) }.forEach { topic ->
            // A value is null where the topology deletes a key from a state topic, as removing a cart does
            driver.createOutputTopic<String, ByteArray?>(topic, StringDeserializer(), ByteArrayDeserializer()).readRecordsToList().forEach { record ->
                val value = record.value()
                when {
                    topic.endsWith(STATE_SUFFIX) ->
                        driver.createInputTopic<String, ByteArray?>(topic, StringSerializer(), ByteArraySerializer()).pipeInput(record.key(), value)
                    value == null -> throw IllegalStateException("The topology deleted ${record.key()} from $topic, which only a state topic has")
                    topic == AggregatesTopology.repliesTopic(prefix) -> replies[record.key()] = CommandReply.parse(String(value))
                    else -> publish(topic, record.key(), value, record.headers().map { header -> header.key() to header.value() })
                }
            }
        }
        return replies
    }

    override fun stateOf(name: String): ReadOnlyKeyValueStore<String, ByteArray> =
        driver.getKeyValueStore(AggregatesTopology.stateStore(name))

    override fun close() = driver.close()

    private companion object {
        // What every state topic's name ends with, as AggregatesTopology names them
        val STATE_SUFFIX = AggregatesTopology.stateTopic("", "")
    }
}
