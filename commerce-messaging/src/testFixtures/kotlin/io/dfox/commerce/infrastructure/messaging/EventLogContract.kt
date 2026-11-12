package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.unwrap
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * What every [EventLog] must do, whether it's in memory or on a broker, so that a test that uses
 * the log in memory holds for the real one. Which partition a key goes to is the log's own
 * choice, so these tests only rely on records with the same key staying together and in order.
 */
abstract class EventLogContract {

    protected var time: Instant = Instant.parse("2026-01-01T12:00:00Z")

    /**
     * A new, empty log that retries a record after [retryDelay], doubling up to [maxRetryDelay],
     * and sets it aside as a dead letter after [maxAttempts], timing each retry by [time]
     */
    protected abstract fun log(
        retryDelay: Duration = 1.seconds,
        maxRetryDelay: Duration = 4.seconds,
        maxAttempts: Int = 3
    ): EventLog<TestMessage>

    private val log by lazy { log() }

    private suspend fun publish(vararg texts: String, key: String = "a", log: EventLog<TestMessage> = this.log) =
        texts.forEach { text -> log.publish(TestMessage(key, text)) }

    /**
     * What [this] has ready, once at least [count] records are, since a broker can take a moment
     * to deliver what was just published. Polling again is safe, since nothing is acknowledged.
     */
    private suspend fun EventConsumer<TestMessage>.ready(count: Int): List<List<LogRecord<TestMessage>>> =
        withTimeout(10.seconds) {
            var records = poll(max = 10, wait = 1.seconds)
            while (records.sumOf { it.size } < count) {
                records = poll(max = 10, wait = 1.seconds)
            }
            records
        }

    private fun List<List<LogRecord<TestMessage>>>.texts() = map { records -> records.map { it.event.unwrap().text } }

    @Test
    fun testKeepsRecordsWithTheSameKeyInOrderAndTogether() = runBlocking {
        publish("a1")
        publish("b1", key = "b")
        publish("a2")

        val ready = log.consumer("test").ready(3).flatten()

        assertEquals(listOf("a1", "a2"), ready.filter { it.key == "a" }.map { it.event.unwrap().text })
        assertEquals(listOf("b1"), ready.filter { it.key == "b" }.map { it.event.unwrap().text })
    }

    @Test
    fun testEachGroupStartsAtTheBeginningAndKeepsItsOwnPlace() = runBlocking {
        publish("a1", "a2")
        val first = log.consumer("first")

        first.acknowledge(first.ready(2).single().first())

        assertEquals(listOf(listOf("a2")), first.ready(1).texts())
        assertEquals(listOf(listOf("a1", "a2")), log.consumer("second").ready(2).texts())
    }

    @Test
    fun testAConsumerMadeAgainCarriesOnWhereItsGroupLeftOff() = runBlocking {
        publish("a1", "a2")
        val consumer = log.consumer("test")
        consumer.acknowledge(consumer.ready(2).single().first())

        assertEquals(listOf(listOf("a2")), log.consumer("test").ready(1).texts())
    }

    @Test
    fun testARecordThatIsNeitherAcknowledgedNorRetriedComesAgain() = runBlocking {
        publish("a1", "a2")
        val consumer = log.consumer("test")
        val _ = consumer.ready(2)

        assertEquals(listOf(listOf("a1", "a2")), consumer.ready(2).texts())
    }

    @Test
    fun testARecordToBeTriedAgainWaitsLongerAfterEachFailure() = runBlocking {
        publish("a1")
        val consumer = log.consumer("test")
        val failing = consumer.ready(1).single().single()

        val _ = consumer.retryLater(failing, "Down")
        assertEquals(emptyList(), consumer.poll(max = 10))
        time += 1.seconds
        assertEquals(listOf(listOf("a1")), consumer.ready(1).texts())

        val _ = consumer.retryLater(failing, "Down")
        time += 1.seconds
        assertEquals(emptyList(), consumer.poll(max = 10))
        time += 1.seconds
        assertEquals(listOf(listOf("a1")), consumer.ready(1).texts())
        assertEquals("Down", consumer.progress().lastError)
    }

    @Test
    fun testAcknowledgingARetriedRecordClearsTheError() = runBlocking {
        publish("a1")
        val consumer = log.consumer("test")
        val failing = consumer.ready(1).single().single()
        val _ = consumer.retryLater(failing, "Down")
        time += 1.seconds

        consumer.acknowledge(consumer.ready(1).single().single())

        assertEquals(null, consumer.progress().lastError)
        assertEquals(0, consumer.progress().backlog)
    }

    @Test
    fun testARecordFailingTooOftenBecomesADeadLetterAndTheLogMovesPastIt() = runBlocking {
        publish("a1", "a2")
        val consumer = log.consumer("test")
        val poison = consumer.ready(2).single().first()

        val outcomes = List(3) {
            time += 10.seconds
            consumer.retryLater(poison, "Unreadable")
        }

        assertEquals(listOf(listOf("a2")), consumer.ready(1).texts())
        assertEquals(poison, log.read(poison.position))
        assertEquals(listOf(null, null), outcomes.take(2))
        val deadLetter = assertNotNull(outcomes.last())
        assertEquals(poison, deadLetter.record)
        assertEquals(3, deadLetter.attempts)
        assertEquals("Unreadable", deadLetter.lastError)
    }

    @Test
    fun testReadingAPositionGivesItsRecordWithoutMovingAnyGroup() = runBlocking {
        val first = log.publish(TestMessage("a", "a1"))
        publish("a2")
        val consumer = log.consumer("test")

        assertEquals("a1", log.read(first)?.event?.unwrap()?.text)
        assertEquals(listOf(listOf("a1", "a2")), consumer.ready(2).texts())
    }

    /** A node that owns [streams], which a test can change, as a rebalance would */
    private class Owning(@Volatile var streams: Set<String>) : Ownership {
        override fun owned(): Map<String, Long> = streams.associateWith { 1L }

        override suspend fun holds(stream: String, epoch: Long): Boolean = true
    }

    /** A node that claimed [stream] with [epoch], which is the latest claim on it while [latest] */
    private class Claimed(private val stream: String, private val epoch: Long, @Volatile var latest: Boolean = true) : Ownership {
        override fun owned(): Map<String, Long> = mapOf(stream to epoch)

        override suspend fun holds(stream: String, epoch: Long): Boolean = latest && stream == this.stream && epoch == this.epoch
    }

    private val stream by lazy { log.streamOf(TestMessage("a", "")) }

    @Test
    fun testAConsumerReadsOnlyItsNodesStreamsAndCarriesOnFromTheGroupsPlaceInOneItTakesOver() = runBlocking {
        // Few enough that a poll, which takes up to 10 from each stream, returns all of a stream's
        val messages = ('a'..'h').map { key -> TestMessage(key.toString(), "text") }
        messages.forEach { log.publish(it) }
        val mine = log.streamOf(messages.first())
        val theirs = messages.filter { log.streamOf(it) != mine }
        val me = Owning(setOf(mine))
        val them = Owning(log.streams().toSet() - mine)
        val consumer = log.consumer("test", me)
        val other = log.consumer("test", them)

        val read = consumer.ready(messages.count { log.streamOf(it) == mine }).flatten()
        val handled = other.ready(theirs.size).flatten().first { it.key == theirs.first().key }
        other.acknowledge(handled)

        assertEquals(setOf(mine), read.map { it.position.stream }.toSet())
        // The other node goes, and this one takes its streams over
        them.streams = emptySet()
        me.streams = log.streams().toSet()
        val taken = consumer.ready(theirs.size).flatten().filter { it.position.stream != mine }
        assertEquals(theirs.map { it.key }.toSet() - handled.key, taken.map { it.key }.toSet())
    }

    @Test
    fun testProgressCountsWhatsLeft() = runBlocking {
        publish("a1", "a2")
        publish("b1", key = "b")
        val consumer = log.consumer("test")
        consumer.acknowledge(consumer.ready(3).flatten().first { it.key == "a" })

        val progress = consumer.progress()

        assertEquals(2, progress.backlog)
        assertEquals(1, progress.partitions.sumOf { it.handled })
        assertEquals(3, progress.partitions.sumOf { it.end })
    }

    @Test
    fun testAcknowledgingARecordOutOfOrderIsABug() = runBlocking {
        publish("a1", "a2")
        val consumer = log.consumer("test")

        val _ = assertFailsWith<IllegalStateException> {
            consumer.acknowledge(consumer.ready(2).single().last())
        }
    }

    @Test
    fun testReadsEveryRecord() = runBlocking {
        publish("a1")
        publish("b1", key = "b")

        assertEquals(setOf("a1", "b1"), log.readAll().toList().map { it.event.unwrap().text }.toSet())
    }

    @Test
    fun testReadingEveryRecordStopsAtTheEndTheLogHadWhenItBegan() = runBlocking {
        publish("a1", "a2")
        publish("b1", key = "b")

        // a3 is published part way through, so it's past the end the read began with
        val read = withTimeout(10.seconds) {
            log.readAll()
                .onEach { record -> if (record.event.unwrap().text == "a1") publish("a3") }
                .toList()
        }

        assertEquals(listOf("a1", "a2"), read.filter { it.key == "a" }.map { it.event.unwrap().text })
        assertEquals(listOf("b1"), read.filter { it.key == "b" }.map { it.event.unwrap().text })
    }

    @Test
    fun testAConsumerThatHandledEveryRecordedChangeHasNoBacklog() = runBlocking {
        AggregateLog(log).record(TestMessage("a", "placed"))
        val consumer = log.consumer("test")

        consumer.acknowledge(consumer.ready(1).single().single())

        // A broker may only notice that it has reached the end on a later poll
        withTimeout(10.seconds) {
            while (consumer.progress().backlog > 0) {
                assertEquals(emptyList(), consumer.poll(max = 10, wait = 100.milliseconds))
            }
        }
    }

    @Test
    fun testAChangeIsWrittenWithTheEpochItsNodeClaimedItsStreamWith() = runBlocking {
        log.claim(stream, 3)

        val position = AggregateLog(log, Claimed(stream, 3)).record(TestMessage("a", "a1"))

        assertEquals(listOf(position), log.readAll().toList().map { it.position })
        assertEquals(3, (position as PartitionOffset).epoch)
    }

    @Test
    fun testANodeWhoseClaimWasOvertakenCantCountItsChangeAsSaved() = runBlocking {
        val overtaken = Claimed(stream, 3, latest = false)

        val _ = assertFailsWith<IllegalStateException> { AggregateLog(log, overtaken).record(TestMessage("a", "a1")) }
    }

    @Test
    fun testANodeCantRecordAChangeInAStreamItDoesntOwn() = runBlocking {
        val ownsNothing = Owning(emptySet())

        val _ = assertFailsWith<IllegalStateException> {
            AggregateLog(log, ownsNothing).record(TestMessage("a", "a1"))
        }

        assertEquals(emptyList(), log.readAll().toList())
    }

    @Test
    fun testARecordGoesToTheStreamTheLogSaysItWill() = runBlocking {
        val messages = ('a'..'z').map { key -> TestMessage(key.toString(), "text") }

        val streams = messages.map { message -> log.publish(message).stream }

        assertEquals(messages.map { log.streamOf(it) }, streams)
    }

    @Test
    fun testReadingOnlySomeStreamsLeavesTheOthersOut() = runBlocking {
        val messages = ('a'..'z').map { key -> TestMessage(key.toString(), "text") }
        messages.forEach { log.publish(it) }
        val stream = log.streamOf(messages.first())

        val read = log.readAll(streams = { it == stream }).toList()

        assertEquals(messages.filter { log.streamOf(it) == stream }.map { it.key }, read.map { it.key })
    }

    @Test
    fun testPublishingSaysWhereTheRecordWent() = runBlocking {
        val first = log.publish(TestMessage("a", "a1"))
        val second = log.publish(TestMessage("a", "a2"))

        assertEquals(listOf(first, second), log.readAll().toList().map { it.position })
        assertEquals(first.stream, second.stream)
    }

    @Test
    fun testAPositionKeptAsTextIsReadBackAsTheSamePosition() = runBlocking {
        val position = log.publish(TestMessage("a", "a1"))

        assertEquals(position, log.positionOf(position.encoded()))
    }

    @Test
    fun testAPositionReachesItselfAndEarlierPositionsInItsStreamOnly() = runBlocking {
        val a1 = log.publish(TestMessage("a", "a1"))
        val a2 = log.publish(TestMessage("a", "a2"))
        val b1 = log.publish(TestMessage("b", "b1"))

        assertTrue(a2.reaches(a1))
        assertTrue(a2.reaches(a2))
        assertFalse(a1.reaches(a2))
        // Records under different keys may share a stream, and only then is one after the other
        assertEquals(a2.stream == b1.stream, a2.reaches(b1) || b1.reaches(a2))
    }

    @Test
    fun testReadingAfterPositionsReadsOnlyWhatCameAfterThemAndAStreamWithNoneFromItsStart() = runBlocking {
        val a1 = log.publish(TestMessage("a", "a1"))
        val _ = log.publish(TestMessage("a", "a2"))
        val _ = log.publish(TestMessage("b", "b1"))

        val read = log.readAll(after = listOf(a1)).toList()

        assertEquals(listOf("a2"), read.filter { it.key == "a" }.map { it.event.unwrap().text })
        assertEquals(listOf("b1"), read.filter { it.key == "b" }.map { it.event.unwrap().text })
    }

    @Test
    fun testRecordingAChangeSaysWhereItsEventWent() = runBlocking {
        val aggregate = AggregateLog(log)

        val first = aggregate.record(TestMessage("a", "a1"))
        val second = aggregate.record(TestMessage("a", "a2"))

        assertEquals(listOf(first, second), log.readAll().toList().map { it.position })
    }

    @Test
    fun testAPollWaitsForARecordToArrive() = runBlocking {
        val consumer = log.consumer("test")
        val polled = async(start = CoroutineStart.UNDISPATCHED) { consumer.poll(max = 10, wait = 10.seconds) }

        publish("a1")

        assertEquals(listOf(listOf("a1")), withTimeout(10.seconds) { polled.await() }.texts())
    }

    @Test
    fun testAPollWithNothingToReadReturnsEmptyAfterItsWait() = runBlocking {
        assertEquals(emptyList(), log.consumer("test").poll(max = 10, wait = 100.milliseconds))
    }

    @Test
    fun testFollowingStartsWithTheMostRecentAndThenGetsEachNewRecord() = runBlocking {
        publish("a1", "a2", "a3")

        // a4 is published once following has begun, so it can't be counted among the most recent
        val followed = withTimeout(10.seconds) {
            log.follow(recent = 2)
                .onEach { record -> if (record.event.unwrap().text == "a2") publish("a4") }
                .take(3)
                .toList()
        }

        assertEquals(listOf("a2", "a3", "a4"), followed.map { it.event.unwrap().text })
    }

    /** "before" from the stream's first owner, then a claim by the next, after which the first writes "stale" and the next "after" */
    @IgnorableReturnValue
    private suspend fun claimedPartWay(): LogPosition {
        log.publish(TestMessage("a", "before"), epoch = 1)
        log.claim(stream, 2)
        log.publish(TestMessage("a", "stale"), epoch = 1)
        return log.publish(TestMessage("a", "after"), epoch = 2)
    }

    @Test
    fun testEveryReaderLeavesOutWhatAnEarlierOwnerWritesAfterAClaim() = runBlocking {
        claimedPartWay()

        assertEquals(listOf("before", "after"), log.readAll().toList().map { it.event.unwrap().text })
        assertEquals(listOf(listOf("before", "after")), log.consumer("test").ready(2).texts())
        val followed = withTimeout(10.seconds) { log.follow(recent = 10).take(2).toList() }
        assertEquals(listOf("before", "after"), followed.map { it.event.unwrap().text })
    }

    @Test
    fun testARecordWrittenWithoutAClaimIsNeverLeftOut() = runBlocking {
        log.claim(stream, 2)

        log.publish(TestMessage("a", "report"))

        assertEquals(listOf("report"), log.readAll().toList().map { it.event.unwrap().text })
    }

    @Test
    fun testAReadStartingAfterAClaimStillLeavesOutWhatItFencesOff() = runBlocking {
        val after = claimedPartWay()
        log.publish(TestMessage("a", "later stale"), epoch = 1)
        log.publish(TestMessage("a", "later"), epoch = 2)

        // As a store keeps a position as text and gives it back
        val kept = log.positionOf(after.encoded())

        assertEquals(listOf("later"), log.readAll(after = listOf(kept)).toList().map { it.event.unwrap().text })
    }

    @Test
    fun testAGroupMovesPastWhatAClaimFencesOffAndRemembersTheClaim() = runBlocking {
        claimedPartWay()
        val consumer = log.consumer("test")
        consumer.ready(2).flatten().forEach { consumer.acknowledge(it) }
        log.publish(TestMessage("a", "later stale"), epoch = 1)
        log.publish(TestMessage("a", "later"), epoch = 2)

        // Made again, it carries on from the group's place, still knowing of the claim
        val again = log.consumer("test")

        assertEquals(listOf(listOf("later")), again.ready(1).texts())
        again.acknowledge(again.ready(1).single().single())
        withTimeout(10.seconds) {
            while (again.progress().backlog > 0) {
                assertEquals(emptyList(), again.poll(max = 10, wait = 100.milliseconds))
            }
        }
    }

    @Test
    fun testAPublishedEventIsReadBackEqual() = runBlocking {
        val message = TestMessage("a", "Ünïcödé ✓")

        log.publish(message)

        assertEquals(message, log.readAll().toList().single().event.unwrap())
    }
}
