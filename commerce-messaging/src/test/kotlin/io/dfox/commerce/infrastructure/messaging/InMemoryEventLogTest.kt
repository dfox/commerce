package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.service.PartitionProgress
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.toList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration

class InMemoryEventLogTest : EventLogContract() {

    override fun log(retryDelay: Duration, maxRetryDelay: Duration, maxAttempts: Int): EventLog<TestMessage> =
        InMemoryEventLog(
            TestMessage.spec("test"),
            retryDelay = retryDelay,
            maxRetryDelay = maxRetryDelay,
            maxAttempts = maxAttempts,
            clock = { time }
        )

    // "a" and "b" hash to different partitions of two: 97 is odd and 98 is even
    private val log = log()

    private suspend fun EventConsumer<TestMessage>.pollTexts() =
        poll(max = 10).map { records -> records.map { it.event.unwrap().text } }

    @Test
    fun testSplitsRecordsAcrossPartitionsByKey() = runBlocking {
        log.publish(TestMessage("a", "a1"))
        log.publish(TestMessage("b", "b1"))
        log.publish(TestMessage("a", "a2"))

        assertEquals(listOf(listOf("b1"), listOf("a1", "a2")), log.consumer("test").pollTexts())
    }

    @Test
    fun testAKeyWhoseHashIsTheLowestIntStillHasAPartition() = runBlocking {
        // Its absolute value is still negative, and leaves a remainder when there are three partitions
        val key = "polygenelubricants"
        assertEquals(Int.MIN_VALUE, key.hashCode())
        val log = InMemoryEventLog(TestMessage.spec("test"), partitionCount = 3)

        log.publish(TestMessage(key, "k1"))

        assertEquals(listOf("k1"), log.readAll().toList().map { it.event.unwrap().text })
    }

    @Test
    fun testAFailureHoldsUpOnlyItsOwnPartition() = runBlocking {
        log.publish(TestMessage("a", "a1"))
        log.publish(TestMessage("b", "b1"))
        val consumer = log.consumer("test")
        val failing = consumer.poll(max = 10).flatten().single { it.key == "a" }

        val _ = consumer.retryLater(failing, "Down")

        assertEquals(listOf(listOf("b1")), consumer.pollTexts())
    }

    @Test
    fun testProgressCountsWhatsLeftInEachPartition() = runBlocking {
        log.publish(TestMessage("a", "a1"))
        log.publish(TestMessage("a", "a2"))
        log.publish(TestMessage("b", "b1"))
        val consumer = log.consumer("test")
        consumer.acknowledge(consumer.poll(max = 10).flatten().first { it.key == "a" })

        assertEquals(
            listOf(
                PartitionProgress(partition = 0, handled = 0, end = 1),
                PartitionProgress(partition = 1, handled = 1, end = 2)
            ),
            consumer.progress().partitions
        )
    }

    @Test
    fun testReadingEveryRecordCarriesOnPastTheFirstBatch() = runBlocking {
        val texts = List(InMemoryEventLog.READ_BATCH * 2 + 1) { "a$it" }
        texts.forEach { log.publish(TestMessage("a", it)) }

        assertEquals(texts, log.readAll().toList().map { it.event.unwrap().text })
    }

    @Test
    fun testWithRetentionKeepsOnlyTheNewestAndAGroupBehindSkipsWhatsGone() = runBlocking {
        val log = InMemoryEventLog(TestMessage.spec("operations"), partitionCount = 1, retention = 2)
        val consumer = log.consumer("test")
        listOf("a1", "a2", "a3").forEach { log.publish(TestMessage("a", it)) }

        assertEquals(listOf("a2", "a3"), log.readAll().toList().map { it.event.unwrap().text })
        assertEquals(listOf(listOf("a2", "a3")), consumer.pollTexts())
        assertEquals(PartitionProgress(partition = 0, handled = 1, end = 3), consumer.progress().partitions.single())
    }
}
