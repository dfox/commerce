package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.service.PartitionProgress
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class InMemoryEventLogTest {

    private var time = Instant.parse("2026-01-01T12:00:00Z")

    private val log = InMemoryEventLog(
        name = "sales",
        retryDelay = 1.seconds,
        maxRetryDelay = 4.seconds,
        maxAttempts = 3,
        clock = { time }
    )

    // "a" and "b" hash to different partitions of two: 97 is odd and 98 is even
    private val keyA = "a"
    private val keyB = "b"

    private suspend fun EventConsumer.pollValues() = poll(max = 10).map { lane -> lane.map { it.value } }

    @Test
    fun testKeepsRecordsWithTheSameKeyInOrderInOnePartition() = runBlocking {
        log.publish(keyA, "a1")
        log.publish(keyB, "b1")
        log.publish(keyA, "a2")

        assertEquals(listOf(listOf("b1"), listOf("a1", "a2")), log.consumer("test").pollValues())
        assertEquals(3, log.size.value)
    }

    @Test
    fun testEachGroupStartsAtTheBeginningAndKeepsItsOwnPlace() = runBlocking {
        log.publish(keyA, "a1")
        log.publish(keyA, "a2")
        val first = log.consumer("first")

        first.acknowledge(first.poll(max = 10).single().first())

        assertEquals(listOf(listOf("a2")), first.pollValues())
        assertEquals(listOf(listOf("a1", "a2")), log.consumer("second").pollValues())
    }

    @Test
    fun testAConsumerMadeAgainCarriesOnWhereItsGroupLeftOff() = runBlocking {
        log.publish(keyA, "a1")
        log.publish(keyA, "a2")
        val consumer = log.consumer("test")
        consumer.acknowledge(consumer.poll(max = 10).single().first())

        assertEquals(listOf(listOf("a2")), log.consumer("test").pollValues())
    }

    @Test
    fun testARecordToBeTriedAgainWaitsLongerAfterEachFailure() = runBlocking {
        log.publish(keyA, "a1")
        log.publish(keyB, "b1")
        val consumer = log.consumer("test")
        val failing = consumer.poll(max = 10).flatten().single { it.key == keyA }

        val _ = consumer.retryLater(failing, "Down")

        assertEquals(listOf(listOf("b1")), consumer.pollValues())
        assertEquals(time + 1.seconds, consumer.nextRetryAt())
        time += 1.seconds
        assertEquals(listOf(listOf("b1"), listOf("a1")), consumer.pollValues())

        val _ = consumer.retryLater(failing, "Down")
        assertEquals(time + 2.seconds, consumer.nextRetryAt())
        assertEquals("Down", consumer.progress().lastError)
    }

    @Test
    fun testParksARecordAfterTooManyAttemptsAndMovesPastIt() = runBlocking {
        log.publish(keyA, "a1")
        log.publish(keyA, "a2")
        val consumer = log.consumer("test")
        val poison = consumer.poll(max = 10).single().first()

        val outcomes = List(3) {
            time += 10.seconds
            consumer.retryLater(poison, "Unreadable")
        }

        assertEquals(listOf(listOf("a2")), consumer.pollValues())
        assertEquals(1, consumer.progress().parked)
        assertEquals(listOf(null, null), outcomes.take(2))
        val parked = assertNotNull(outcomes.last())
        assertEquals(poison, parked.record)
        assertEquals(3, parked.attempts)
    }

    @Test
    fun testProgressCountsWhatsLeftInEachPartition() = runBlocking {
        log.publish(keyA, "a1")
        log.publish(keyA, "a2")
        log.publish(keyB, "b1")
        val consumer = log.consumer("test")
        consumer.acknowledge(consumer.poll(max = 10).flatten().first { it.key == keyA })

        val progress = consumer.progress()

        assertEquals(2, progress.backlog)
        assertEquals(
            listOf(
                PartitionProgress(partition = 0, handled = 0, end = 1),
                PartitionProgress(partition = 1, handled = 1, end = 2)
            ),
            progress.partitions
        )
    }

    @Test
    fun testAcknowledgingARecordOutOfOrderIsABug() = runBlocking {
        log.publish(keyA, "a1")
        log.publish(keyA, "a2")
        val consumer = log.consumer("test")

        val _ = assertFailsWith<IllegalStateException> {
            consumer.acknowledge(consumer.poll(max = 10).single().last())
        }
    }

    @Test
    fun testReadsEveryRecord() = runBlocking {
        log.publish(keyA, "a1")
        log.publish(keyB, "b1")

        assertEquals(setOf("a1", "b1"), log.readAll().map { it.value }.toSet())
    }

    @Test
    fun testWithRetentionKeepsOnlyTheNewestAndAGroupBehindSkipsWhatsGone() = runBlocking {
        val log = InMemoryEventLog(name = "operations", partitionCount = 1, retention = 2)
        val consumer = log.consumer("test")
        log.publish(keyA, "a1")
        log.publish(keyA, "a2")
        log.publish(keyA, "a3")

        assertEquals(listOf("a2", "a3"), log.readAll().map { it.value })
        assertEquals(listOf(listOf("a2", "a3")), consumer.pollValues())
        assertEquals(3, log.size.value)
        assertEquals(PartitionProgress(partition = 0, handled = 1, end = 3), consumer.progress().partitions.single())
    }

    @Test
    fun testFollowingStartsWithTheMostRecentAndThenGetsEachNewRecord() = runBlocking {
        log.publish(keyA, "a1")
        log.publish(keyA, "a2")
        log.publish(keyA, "a3")

        val followed = async(start = CoroutineStart.UNDISPATCHED) {
            log.follow(recent = 2).take(3).toList().map { it.value }
        }
        log.publish(keyA, "a4")

        assertEquals(listOf("a2", "a3", "a4"), withTimeout(5.seconds) { followed.await() })
    }
}
