package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.service.Actor
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.awaitAll
import kotlin.test.Test
import kotlin.time.Clock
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
 * What every [EventLog] must do, which each log's own test checks against its real broker. Which
 * partition a key goes to is the log's own choice, so these tests only rely on records with the
 * same key staying together and in order.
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
    fun `keeps records with the same key in order and together`() = runBlocking {
        publish("a1")
        publish("b1", key = "b")
        publish("a2")

        val ready = log.consumer("test").ready(3).flatten()

        assertEquals(listOf("a1", "a2"), ready.filter { it.key == "a" }.map { it.event.unwrap().text })
        assertEquals(listOf("b1"), ready.filter { it.key == "b" }.map { it.event.unwrap().text })
    }

    @Test
    fun `each group starts at the beginning and keeps its own place`() = runBlocking {
        publish("a1", "a2")
        val first = log.consumer("first")

        first.acknowledge(first.ready(2).single().first())

        assertEquals(listOf(listOf("a2")), first.ready(1).texts())
        assertEquals(listOf(listOf("a1", "a2")), log.consumer("second").ready(2).texts())
    }

    @Test
    fun `a consumer made again carries on where its group left off`() = runBlocking {
        publish("a1", "a2")
        val consumer = log.consumer("test")
        consumer.acknowledge(consumer.ready(2).single().first())

        assertEquals(listOf(listOf("a2")), log.consumer("test").ready(1).texts())
    }

    @Test
    fun `a record that is neither acknowledged nor retried comes again`() = runBlocking {
        publish("a1", "a2")
        val consumer = log.consumer("test")
        val _ = consumer.ready(2)

        assertEquals(listOf(listOf("a1", "a2")), consumer.ready(2).texts())
    }

    @Test
    fun `a record to be tried again waits longer after each failure`() = runBlocking {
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
    fun `acknowledging a retried record clears the error`() = runBlocking {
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
    fun `a record failing too often becomes a dead letter and the log moves past it`() = runBlocking {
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
    fun `reading a position gives its record without moving any group`() = runBlocking {
        val first = log.publish(TestMessage("a", "a1"))
        publish("a2")
        val consumer = log.consumer("test")

        assertEquals("a1", log.read(first)?.event?.unwrap()?.text)
        assertEquals(listOf(listOf("a1", "a2")), consumer.ready(2).texts())
    }

    @Test
    fun `progress counts what's left`() = runBlocking {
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
    fun `acknowledging a record out of order is a bug`() = runBlocking {
        publish("a1", "a2")
        val consumer = log.consumer("test")

        val _ = assertFailsWith<IllegalStateException> {
            consumer.acknowledge(consumer.ready(2).single().last())
        }
    }

    @Test
    fun `reads every record`() = runBlocking {
        publish("a1")
        publish("b1", key = "b")

        assertEquals(setOf("a1", "b1"), log.readAll().toList().map { it.event.unwrap().text }.toSet())
    }

    @Test
    fun `reading every record stops at the end the log had when it began`() = runBlocking {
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
    fun `a consumer that handled every recorded change has no backlog`() = runBlocking {
        log.publish(TestMessage("a", "placed"))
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
    fun `a record goes to the stream the log says it will`() = runBlocking {
        val messages = ('a'..'z').map { key -> TestMessage(key.toString(), "text") }

        val streams = messages.map { message -> log.publish(message).stream }

        assertEquals(messages.map { log.streamOf(it) }, streams)
    }

    @Test
    fun `reading only some streams leaves the others out`() = runBlocking {
        val messages = ('a'..'z').map { key -> TestMessage(key.toString(), "text") }
        messages.forEach { log.publish(it) }
        val stream = log.streamOf(messages.first())

        val read = log.readAll(streams = { it == stream }).toList()

        assertEquals(messages.filter { log.streamOf(it) == stream }.map { it.key }, read.map { it.key })
    }

    @Test
    fun `every stream a record can go to is listed`() = runBlocking {
        val messages = ('a'..'z').map { key -> TestMessage(key.toString(), "text") }

        assertTrue(log.streams().containsAll(messages.map { log.streamOf(it) }))
    }

    @Test
    fun `reading no streams reads nothing`() = runBlocking {
        publish("a1")

        assertEquals(emptyList(), log.readAll(streams = { false }).toList())
    }

    @Test
    fun `two reads at once each read every record`() = runBlocking {
        publish("a1", "a2")
        publish("b1", key = "b")

        val reads = listOf(async { log.readAll().toList() }, async { log.readAll().toList() }).awaitAll()

        reads.forEach { read -> assertEquals(setOf("a1", "a2", "b1"), read.map { it.event.unwrap().text }.toSet()) }
    }

    @Test
    fun `publishing says where the record went`() = runBlocking {
        val first = log.publish(TestMessage("a", "a1"))
        val second = log.publish(TestMessage("a", "a2"))

        assertEquals(listOf(first, second), log.readAll().toList().map { it.position })
        assertEquals(first.stream, second.stream)
    }

    @Test
    fun `a position kept as text is read back as the same position`() = runBlocking {
        val position = log.publish(TestMessage("a", "a1"))

        assertEquals(position, log.positionOf(position.encoded()))
    }

    @Test
    fun `a position reaches itself and earlier positions in its stream only`() = runBlocking {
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
    fun `reading after positions reads only what came after them and a stream with none from its start`() = runBlocking {
        val a1 = log.publish(TestMessage("a", "a1"))
        val _ = log.publish(TestMessage("a", "a2"))
        val _ = log.publish(TestMessage("b", "b1"))

        val read = log.readAll(after = listOf(a1)).toList()

        assertEquals(listOf("a2"), read.filter { it.key == "a" }.map { it.event.unwrap().text })
        assertEquals(listOf("b1"), read.filter { it.key == "b" }.map { it.event.unwrap().text })
    }

    @Test
    fun `a poll waits for a record to arrive`() = runBlocking {
        val consumer = log.consumer("test")
        val polled = async(start = CoroutineStart.UNDISPATCHED) { consumer.poll(max = 10, wait = 10.seconds) }

        publish("a1")

        assertEquals(listOf(listOf("a1")), withTimeout(10.seconds) { polled.await() }.texts())
    }

    @Test
    fun `a poll with nothing to read returns empty after its wait`() = runBlocking {
        assertEquals(emptyList(), log.consumer("test").poll(max = 10, wait = 100.milliseconds))
    }

    @Test
    fun `following starts with the most recent and then gets each new record`() = runBlocking {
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

    @Test
    fun `a published event is read back equal`() = runBlocking {
        val message = TestMessage("a", "Ünïcödé ✓")

        log.publish(message)

        assertEquals(message, log.readAll().toList().single().event.unwrap())
    }

    @Test
    fun `a record says when the log took it`() = runBlocking {
        val before = Clock.System.now()
        log.publish(TestMessage("a", "a1"))

        val writtenAt = assertNotNull(log.readAll().toList().single().writtenAt)

        // A broker's clock keeps milliseconds, so it can be up to one behind the test's
        assertTrue(writtenAt >= before - 1.milliseconds && writtenAt <= Clock.System.now())
    }

    @Test
    fun `a record carries the correlation ID it was published with however it is read`() = runBlocking {
        val correlationId = CorrelationId.random()
        val position = withContext(correlationId) { log.publish(TestMessage("a", "a1")) }
        publish("a2")

        val read = listOf(
            log.consumer("test").ready(2).single(),
            log.readAll().toList(),
            listOfNotNull(log.read(position))
        )

        read.forEach { records -> assertEquals(correlationId, records.first().correlationId) }
        assertEquals(null, log.readAll().toList().last().correlationId)
    }

    @Test
    fun `a record carries the actor and via it was published with however it is read`() = runBlocking {
        val actor = Actor.Admin("admin-1")
        val position = withContext(actor + Via("seeding")) { log.publish(TestMessage("a", "a1")) }
        publish("a2")

        val read = listOf(
            log.consumer("test").ready(2).single(),
            log.readAll().toList(),
            listOfNotNull(log.read(position))
        )

        read.forEach { records -> assertEquals(actor to Via("seeding"), records.first().actor to records.first().via) }
        assertEquals(null to null, log.readAll().toList().last().let { it.actor to it.via })
    }
}
