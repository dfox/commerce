package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.infrastructure.avro.AvroCodec
import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.avro.TestMessageAvro
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.EventLogContract
import io.dfox.commerce.infrastructure.messaging.LogTransactions
import io.dfox.commerce.infrastructure.messaging.Publication
import io.dfox.commerce.infrastructure.messaging.TestMessage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.toList
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.TopicPartition
import java.time.Duration as JavaDuration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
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

    private val transactions = KafkaTransactions(connection)

    override fun transactions(): LogTransactions = transactions

    @AfterTest
    fun closeTransactions() = transactions.close()

    override fun log(retryDelay: Duration, maxRetryDelay: Duration, maxAttempts: Int): EventLog<TestMessage> =
        log(name = "test-${Uuid.random()}", retryDelay, maxRetryDelay, maxAttempts)

    private fun log(
        name: String,
        retryDelay: Duration = 1.seconds,
        maxRetryDelay: Duration = 4.seconds,
        maxAttempts: Int = 3,
        mapping: AvroMapping<TestMessage> = TestMessageAvro
    ): KafkaEventLog<TestMessage> {
        connection.createTopic(connection.topicName(name))
        return KafkaEventLog(
            TestMessage.spec(name),
            mapping,
            connection,
            retryDelay = retryDelay,
            maxRetryDelay = maxRetryDelay,
            maxAttempts = maxAttempts,
            clock = { time }
        )
    }

    /** Simulates a record that can't be written, which fails a transaction part way through */
    private fun refusing(text: String) =
        object : AvroMapping<TestMessage> by TestMessageAvro {
            override fun toAvro(event: TestMessage) =
                if (event.text == text) throw IllegalStateException("Can't write $text") else TestMessageAvro.toAvro(event)
        }

    @Test
    fun testATransactionThatFailsPartWayPublishesNothingAndTheNextOneGoesThrough() = runBlocking {
        val orders = log(topicName)
        val sales = log(name = "test-${Uuid.random()}", mapping = refusing("unwritable"))
        val aggregate = AggregateLog(orders, transactions)

        // The order is sent before the sale fails, so only aborting keeps it from being seen
        val _ = assertFailsWith<IllegalStateException> {
            aggregate.record(TestMessage("a", "placed"), listOf(Publication(sales, TestMessage("a", "unwritable"))))
        }
        aggregate.record(TestMessage("a", "placed again"), listOf(Publication(sales, TestMessage("a", "sold"))))

        assertEquals(listOf("placed again"), orders.readAll().toList().map { it.event.unwrap().text })
        assertEquals(listOf("sold"), sales.readAll().toList().map { it.event.unwrap().text })
    }

    @Test
    fun testARecordThatIsntAvroArrivesAsAFailureToDecode() = runBlocking {
        val log = log(topicName)

        connection.send(ProducerRecord(connection.topicName(topicName), "a", "Not Avro".toByteArray()))

        val reason = assertNotNull(log.readAll().toList().single().event.getError()).reason
        assertTrue(reason.startsWith("Can't be read"), reason)
    }

    @Test
    fun testADeadLetterIsCopiedToTheGroupsDeadLetterTopicSayingWhy() = runBlocking {
        val log = log(topicName, maxAttempts = 1)
        log.publish(TestMessage("a", "poison"))
        val consumer = log.consumer("giving-up")
        val poison = withPolled { consumer.poll(max = 10, wait = 1.seconds).flatten() }.single()

        val deadLetter = assertNotNull(consumer.retryLater(poison, "Unreadable"))

        assertEquals(poison, deadLetter.record)
        val copy = readDeadLetters("${connection.topicName(topicName)}.giving-up.dead-letters").single()
        assertEquals("a", copy.key())
        assertEquals("Unreadable", String(copy.headers().lastHeader("commerce.dead-letter.reason").value()))
        val type = String(copy.headers().lastHeader(TYPE_HEADER).value())
        assertEquals(TestMessage("a", "poison"), TestMessageAvro.fromAvro(AvroCodec.decode(type, copy.value()).unwrap()).unwrap())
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
    private fun readDeadLetters(topic: String) =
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
