package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.EventLogContract
import io.dfox.commerce.infrastructure.messaging.TestMessage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.toList
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.TopicPartition
import java.time.Duration as JavaDuration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** The log on a real broker, held to the same contract as the log in memory */
class KafkaEventLogTest : EventLogContract() {

    private val connection = KafkaTestBroker.connection

    private val topicName = "test-${Uuid.random()}"

    override fun log(retryDelay: Duration, maxRetryDelay: Duration, maxAttempts: Int): EventLog<TestMessage> =
        log(name = "test-${Uuid.random()}", retryDelay, maxRetryDelay, maxAttempts)

    private fun log(
        name: String,
        retryDelay: Duration = 1.seconds,
        maxRetryDelay: Duration = 4.seconds,
        maxAttempts: Int = 3
    ): KafkaEventLog<TestMessage> {
        connection.createTopic(connection.topicName(name))
        return KafkaEventLog(
            TestMessage.spec(name),
            TestMessageAvro,
            connection,
            retryDelay = retryDelay,
            maxRetryDelay = maxRetryDelay,
            maxAttempts = maxAttempts,
            clock = { time }
        )
    }

    @Test
    fun testARecordThatIsntAvroArrivesAsAFailureToDecode() = runBlocking {
        val log = log(topicName)

        connection.send(ProducerRecord(connection.topicName(topicName), "a", "Not Avro".toByteArray()))

        val reason = assertNotNull(log.readAll().toList().single().event.getError()).reason
        assertTrue(reason.startsWith("Can't be read"), reason)
    }

    @Test
    fun testAParkedRecordIsCopiedToTheGroupsParkedTopicSayingWhy() = runBlocking {
        val log = log(topicName, maxAttempts = 1)
        log.publish(TestMessage("a", "poison"))
        val consumer = log.consumer("parking")
        val poison = withPolled { consumer.poll(max = 10, wait = 1.seconds).flatten() }.single()

        val parked = assertNotNull(consumer.retryLater(poison, "Unreadable"))

        assertEquals(poison, parked.record)
        val copy = readParked("${connection.topicName(topicName)}.parking.parked").single()
        assertEquals("a", copy.key())
        assertEquals("Unreadable", String(copy.headers().lastHeader("commerce.parked.reason").value()))
        assertEquals(TestMessage("a", "poison"), TestMessageAvro.fromAvro(AvroCodec.decode(copy.headers(), copy.value()).unwrap()).unwrap())
    }

    /** Polls until something arrives, since a broker can take a moment to deliver */
    private suspend fun <T> withPolled(poll: suspend () -> List<T>): List<T> {
        repeat(10) {
            val records = poll()
            if (records.isNotEmpty()) {
                return records
            }
        }
        return emptyList()
    }

    /** Everything on [topic], read from the start by a consumer in no group */
    private fun readParked(topic: String) =
        connection.consumer(group = null).use { consumer ->
            val partitions = connection.partitionsOf(topic)
            consumer.assign(partitions)
            consumer.seekToBeginning(partitions)
            val ends = consumer.endOffsets(partitions)
            buildList {
                while (partitions.any { partition: TopicPartition -> consumer.position(partition) < ends.getValue(partition) }) {
                    addAll(consumer.poll(JavaDuration.ofMillis(100)))
                }
            }
        }
}
