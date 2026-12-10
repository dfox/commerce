package io.dfox.commerce.infrastructure.backoffice

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.dfox.commerce.infrastructure.messaging.EventConsumer
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.JsonMessages
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.SoleSweeper
import io.dfox.commerce.infrastructure.messaging.Sweeper
import io.dfox.commerce.infrastructure.messaging.PartitionOffset
import io.dfox.commerce.infrastructure.messaging.Via
import io.dfox.commerce.infrastructure.search.RecordDocument
import io.dfox.commerce.infrastructure.search.RecordIndex
import io.dfox.commerce.infrastructure.search.RecordPage
import io.dfox.commerce.infrastructure.search.RecordPlace
import io.dfox.commerce.service.Actor
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.service.backoffice.RecordCursor
import io.dfox.commerce.service.backoffice.RecordView
import io.dfox.commerce.service.coVerifyCalled
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid

class IndexedRecordsTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val index = mockk<RecordIndex>()
    private val serviceLog = RecordingServiceLog()
    private val correlationId = CorrelationId.random()
    private val shopper = Actor.Shopper(ShopperId.random())

    // Every batch the index was given, in order, which a running indexer adds to from its own threads
    private val written = CopyOnWriteArrayList<List<RecordDocument>>()

    init {
        coEvery { index.putAll(any()) } answers { written += firstArg<Collection<RecordDocument>>().toList() }
        coEvery { index.isBuilt() } returns false
        coEvery { index.markBuilt() } returns Unit
        coEvery { index.refresh() } returns Unit
    }

    /** A record of a restock at [offset] in "inventory", written for the shopper's request through a subscription */
    private fun record(offset: Long): LogRecord<Any> =
        LogRecord(
            log = "inventory",
            position = PartitionOffset(0, offset),
            key = "restock-$offset",
            event = Ok(StockRestocked(RestockId.random())),
            correlationId = correlationId,
            actor = shopper,
            via = Via("inventory-from-sales"),
            writtenAt = at
        )

    /** [record] as the index keeps it */
    private fun documentOf(record: LogRecord<Any>): RecordDocument {
        val json = JsonMessages.recordJson(record)
        return RecordDocument(
            id = "inventory/${record.position.ordered()}",
            log = "inventory",
            key = record.key,
            type = json.type,
            level = json.level,
            writtenAt = at,
            correlationId = correlationId.toString(),
            actor = shopper.toString(),
            via = "inventory-from-sales",
            details = json.json
        )
    }

    /** A log named "inventory", whose group hands over each of [polls] in turn and then waits, holding [all] */
    private fun logOf(vararg polls: List<LogRecord<Any>>, all: List<LogRecord<Any>> = emptyList()): Pair<EventLog<Any>, EventConsumer<Any>> =
        partitionedLogOf(polls.map { listOf(it) }, all)

    /** A log named "inventory", whose group hands over each of [polls], a list for each partition, in turn and then waits, holding [all] */
    private fun partitionedLogOf(polls: List<List<List<LogRecord<Any>>>>, all: List<LogRecord<Any>> = emptyList()): Pair<EventLog<Any>, EventConsumer<Any>> {
        val consumer = mockk<EventConsumer<Any>>()
        val waiting = polls.toMutableList()
        // A poll with nothing to hand over waits, as a real one does, rather than letting a running loop spin
        coEvery { consumer.poll(any(), any()) } coAnswers {
            waiting.removeFirstOrNull() ?: emptyList<List<LogRecord<Any>>>().also { delay(10) }
        }
        coEvery { consumer.acknowledge(any()) } returns Unit
        val log = mockk<EventLog<Any>>()
        every { log.name } returns "inventory"
        every { log.consumer("records") } returns consumer
        every { log.readAll(any(), any()) } returns flowOf(*all.toTypedArray())
        return log to consumer
    }

    private fun records(
        vararg logs: EventLog<*>,
        gatherFor: Duration = 10.milliseconds,
        sweeper: Sweeper = SoleSweeper,
        checkBuiltEvery: Duration = 1.hours
    ) =
        IndexedRecords(
            logs = logs.toList(),
            index,
            serviceLog,
            clock = { at },
            pollInterval = 10.milliseconds,
            gatherFor = gatherFor,
            sweeper = sweeper,
            checkBuiltEvery = checkBuiltEvery
        )

    @Test
    fun `writes each waiting record as the logger writes it, and acknowledges it once it's written`() = runBlocking {
        val first = record(1)
        val second = record(2)
        val (log, consumer) = logOf(listOf(first, second))

        assertEquals(2, records(log).runOnce())

        assertEquals(listOf(listOf(documentOf(first), documentOf(second))), written)
        coVerifyCalled { consumer.acknowledge(first) }
        coVerifyCalled { consumer.acknowledge(second) }
    }

    @Test
    fun `a record that can't be read is kept as what went wrong reading it`() = runBlocking {
        val unreadable = LogRecord<Any>("inventory", PartitionOffset(0, 1), key = "broken", Err(EventDecodeFailed("Unknown event")), correlationId = null, writtenAt = at)
        val (log, _) = logOf(listOf(unreadable))

        val _ = records(log).runOnce()

        val document = written.single().single()
        assertEquals("EventDecodeFailed" to "WARN", document.type to document.level)
        assertEquals(null to null, document.correlationId to document.actor)
    }

    @Test
    fun `a record that can't be written is reported, and kept as one that can't be read, so the rest are written`() = runBlocking {
        val unwritable = record(1).copy(event = Ok(Unwritable()))
        val (log, consumer) = logOf(listOf(unwritable, record(2)), all = listOf(unwritable, record(2)))

        val _ = records(log).runOnce()
        val _ = records(log).buildIfNew()

        val (group, build) = written.map { batch -> batch.map { document -> document.type } }
        assertEquals(listOf("EventDecodeFailed", "StockRestocked"), group)
        assertEquals(group, build)
        coVerifyCalled { consumer.acknowledge(unwritable) }
        assertEquals(listOf("inventory", "inventory"), serviceLog.events.map { (it as RecordIndexingFailed).log })
    }

    @Test
    fun `a batch the index refuses isn't acknowledged, so it comes again`() = runBlocking {
        val (log, consumer) = logOf(listOf(record(1)))
        coEvery { index.putAll(any()) } throws IllegalStateException("OpenSearch is down")

        val _ = assertFailsWith<IllegalStateException> { records(log).runOnce() }

        coVerifyCalled(times = 0) { consumer.acknowledge(any()) }
    }

    @Test
    fun `a record the index refuses is kept as why, and reported, so the rest are written`() = runBlocking {
        val refused = record(2)
        val (log, consumer) = logOf(listOf(record(1), refused, record(3)))
        // An index that takes anything but the refused record as it was written
        coEvery { index.putAll(any()) } answers {
            val batch = firstArg<Collection<RecordDocument>>().toList()
            if (batch.any { it.id == documentOf(refused).id && it.type != "EventDecodeFailed" }) {
                throw IllegalStateException("OpenSearch refused records: too long")
            }
            written += batch
        }

        val _ = records(log).runOnce()

        assertEquals(listOf("StockRestocked", "EventDecodeFailed", "StockRestocked"), written.map { it.single().type })
        assertTrue(written[1].single().details.contains("Couldn't be indexed: OpenSearch refused records: too long"), written[1].single().details)
        coVerifyCalled { consumer.acknowledge(refused) }
        assertEquals("inventory", assertIs<RecordIndexingFailed>(serviceLog.events.single()).log)
    }

    @Test
    fun `a write that's cancelled while trying a refused batch one record at a time isn't kept as refused`() = runBlocking {
        val (log, consumer) = logOf(listOf(record(1)))
        coEvery { index.putAll(any()) } throws IllegalStateException("OpenSearch refused records") andThenThrows CancellationException("Stopping")

        val _ = assertFailsWith<CancellationException> { records(log).runOnce() }

        coVerifyCalled(times = 2) { index.putAll(any()) }
        coVerifyCalled(times = 0) { consumer.acknowledge(any()) }
        assertEquals(emptyList(), serviceLog.events)
    }

    @Test
    fun `a record that doesn't say when it was written is kept at the start of time, however often it's written`() = runBlocking {
        val undated = record(1).copy(writtenAt = null)
        val (log, _) = logOf(listOf(undated), all = listOf(undated))

        val _ = IndexedRecords(logs = listOf(log), index, serviceLog, clock = { at }).runOnce()
        val _ = IndexedRecords(logs = listOf(log), index, serviceLog, clock = { at + 1.minutes }).buildIfNew()

        assertEquals(listOf(Instant.fromEpochMilliseconds(0), Instant.fromEpochMilliseconds(0)), written.map { it.single().writtenAt })
    }

    @Test
    fun `a new index is built from everything each log holds, and marked built`() = runBlocking {
        val held = (1L..3L).map(::record)
        val (log, _) = logOf(all = held)

        assertEquals(3, records(log).buildIfNew())

        assertEquals(held.map(::documentOf), written.flatten())
        coVerifyCalled { index.markBuilt() }
    }

    @Test
    fun `an index that's been built isn't built again`() = runBlocking {
        val (log, _) = logOf(all = listOf(record(1)))
        coEvery { index.isBuilt() } returns true

        assertEquals(0, records(log).buildIfNew())
        assertEquals(emptyList(), written)
    }

    @Test
    fun `when running it builds a new index beside the group, and reports a batch that fails`() = runBlocking {
        val (log, _) = logOf(listOf(record(1)), all = listOf(record(2)))
        coEvery { index.putAll(any()) } answers {
            val batch = firstArg<Collection<RecordDocument>>().toList()
            if (batch.any { it.id == "inventory/${PartitionOffset(0, 1).ordered()}" }) {
                throw IllegalStateException("OpenSearch is down")
            }
            written += batch
        }

        val job = records(log).launchIn(this)
        withTimeout(10.seconds) {
            while (written.flatten().none { it.id == "inventory/${PartitionOffset(0, 2).ordered()}" } || serviceLog.events.isEmpty()) {
                delay(10)
            }
        }
        job.cancel()

        assertEquals("inventory", assertIs<RecordIndexingFailed>(serviceLog.events.first()).log)
    }

    @Test
    fun `when running it waits after writing a batch, so what arrives meanwhile goes in the next one`() = runBlocking {
        val first = record(1)
        val (log, _) = logOf(listOf(first), listOf(record(2)))
        coEvery { index.isBuilt() } returns true

        val job = records(log, gatherFor = 1.hours).launchIn(this)
        withTimeout(10.seconds) {
            while (written.isEmpty()) {
                delay(10)
            }
        }
        // Long enough for the second batch to have been written, had it not waited
        delay(200)
        job.cancel()

        assertEquals(listOf(listOf(documentOf(first))), written)
    }

    @Test
    fun `when running it reads again straight away after a full batch, since more is waiting`() = runBlocking {
        val full = (1L..500L).map { record(it) }
        val (log, _) = logOf(full, listOf(record(501)))
        coEvery { index.isBuilt() } returns true

        val job = records(log, gatherFor = 1.hours).launchIn(this)
        withTimeout(10.seconds) {
            while (written.size < 2) {
                delay(10)
            }
        }
        job.cancel()

        assertEquals(listOf(500, 1), written.map { it.size })
    }

    @Test
    fun `when running it waits after a batch from several partitions that filled none of them`() = runBlocking {
        // More records than a batch holds, but less than a full one from either partition
        val first = (1L..300L).map { record(it) }
        val second = (1L..300L).map { record(it).copy(position = PartitionOffset(1, it)) }
        val (log, _) = partitionedLogOf(listOf(listOf(first, second), listOf(listOf(record(301)))))
        coEvery { index.isBuilt() } returns true

        val job = records(log, gatherFor = 1.hours).launchIn(this)
        withTimeout(10.seconds) {
            while (written.isEmpty()) {
                delay(10)
            }
        }
        // Long enough for the next batch to have been written, had it not waited
        delay(200)
        job.cancel()

        assertEquals(listOf(600), written.map { it.size })
    }

    @Test
    fun `when running an index that's lost after it was built is built again`() = runBlocking {
        val (log, _) = logOf()
        val built = CompletableDeferred<Unit>()
        coEvery { index.isBuilt() } returns true andThen false
        coEvery { index.markBuilt() } answers { val _ = built.complete(Unit) }

        val job = records(log, checkBuiltEvery = 10.milliseconds).launchIn(this)
        withTimeout(10.seconds) { built.await() }
        job.cancel()
    }

    @Test
    fun `when running only the node that sweeps builds the index`() = runBlocking {
        val (log, _) = logOf()
        coEvery { index.isBuilt() } returns false

        val elsewhere = object : Sweeper {
            override fun sweepsHere() = false
        }

        val job = records(log, sweeper = elsewhere, checkBuiltEvery = 10.milliseconds).launchIn(this)
        // Long enough for several checks, had this node made them
        delay(200)
        job.cancel()

        coVerifyCalled(times = 0) { index.isBuilt() }
        coVerifyCalled(times = 0) { index.markBuilt() }
    }

    @Test
    fun `when running a build that fails is reported and tried again`() = runBlocking {
        val (log, _) = logOf()
        val built = CompletableDeferred<Unit>()
        coEvery { index.isBuilt() } throws IllegalStateException("OpenSearch is down") andThen false
        coEvery { index.markBuilt() } answers { val _ = built.complete(Unit) }

        val job = records(log).launchIn(this)
        withTimeout(10.seconds) { built.await() }
        job.cancel()

        assertEquals("build", assertIs<RecordIndexingFailed>(serviceLog.events.single()).log)
    }

    @Test
    fun `when running a build that keeps failing is tried less often each time`() = runBlocking {
        val (log, _) = logOf()
        val tries = AtomicInteger()
        coEvery { index.isBuilt() } answers {
            val _ = tries.incrementAndGet()
            throw IllegalStateException("OpenSearch is down")
        }

        val job = records(log).launchIn(this)
        // At 10, 20, 40, 80 and 160 milliseconds apart, the tries come to six in this time, where
        // trying every 10 would come to about forty
        delay(400)
        job.cancel()

        assertTrue(tries.get() in 2..8, "Tried ${tries.get()} times")
    }

    @Test
    fun `finds a correlation ID's records and an actor's in the index, each a page at a time`() = runBlocking {
        val request = Uuid.random()
        val document = documentOf(record(1)).copy(correlationId = request.toString())
        val place = RecordPlace(at, "inventory/0@1")
        coEvery { index.findByCorrelationId(request.toString(), place, 10) } returns RecordPage(listOf(document), next = place)
        coEvery { index.findByActor(shopper.toString(), null, 10) } returns RecordPage(emptyList(), next = null)
        val view = RecordView(
            id = document.id,
            log = "inventory",
            key = document.key,
            type = document.type,
            level = document.level,
            writtenAt = at,
            correlationId = request,
            actor = shopper,
            via = "inventory-from-sales",
            details = document.details
        )
        val records = records()

        assertEquals(
            Page(listOf(view), RecordCursor(at, "inventory/0@1")),
            records.findByCorrelationId(request, RecordCursor(at, "inventory/0@1"), 10)
        )
        assertEquals(Page<RecordView, RecordCursor>(emptyList(), next = null), records.findByActor(shopper, after = null, size = 10))
    }
}

/** An event whose property throws when it's read, as one Jackson can't write does */
private class Unwritable {
    @Suppress("unused")
    val value: String get() = throw IllegalStateException("Can't be read")
}
