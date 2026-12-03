package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.Actor
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.backoffice.ReplayFailure
import io.dfox.commerce.service.coVerifyCalled
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException
import kotlin.test.assertFailsWith
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * What a subscription does with the records its log hands it. When the log hands a record over
 * again, and when it sets one aside, is the log's own business, which EventLogContract holds every
 * log to.
 */
class SubscriptionTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val log = mockk<EventLog<InventoryIntegrationEvent>>()
    private val consumer = mockk<EventConsumer<InventoryIntegrationEvent>>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val handled = mutableListOf<InventoryIntegrationEvent>()
    private val failing = mutableSetOf<InventoryIntegrationEvent>()
    private val deadLettered = mutableListOf<EventDeadLettered>()

    // What the handler does first for each event, such as waiting for another to be handled
    private var before: suspend (InventoryIntegrationEvent) -> Unit = {}

    private data object Refused : ServiceError

    init {
        every { log.name } returns "inventory"
        every { log.consumer("test") } returns consumer
        coEvery { consumer.acknowledge(any()) } returns Unit
        coEvery { consumer.retryLater(any(), any()) } returns null
    }

    /** Handles every event, unless it's one of [failing] */
    private suspend fun handle(event: InventoryIntegrationEvent): Result<Unit, ServiceError> {
        before(event)
        return if (event in failing) {
            Err(Refused)
        }
        else {
            handled.add(event)
            Ok(Unit)
        }
    }

    private fun subscription(deadLetters: DeadLetterRecorder = DeadLetterRecorder { deadLettered.add(it) }) =
        Subscription(
            name = "test",
            log,
            serviceLog,
            deadLetters,
            pollInterval = 50.milliseconds,
            clock = { at }
        ) {
            handle(it)
        }

    /**
     * A record of [event], or of one that couldn't be read for [unreadable], published for
     * [correlationId] and [actor]
     */
    private fun record(
        event: InventoryIntegrationEvent = StockRestocked(RestockId.random()),
        correlationId: CorrelationId? = null,
        unreadable: String? = null,
        actor: Actor? = null
    ): LogRecord<InventoryIntegrationEvent> =
        LogRecord(
            log = "inventory",
            position = mockk(),
            key = event.key,
            event = if (unreadable == null) Ok(event) else Err(EventDecodeFailed(unreadable)),
            correlationId,
            actor
        )

    /** The next poll hands over [partitions], each a list of records in its order, and later polls nothing */
    private fun polls(vararg partitions: List<LogRecord<InventoryIntegrationEvent>>) {
        coEvery { consumer.poll(any(), any()) } returnsMany listOf(partitions.toList()) andThen emptyList()
    }

    @Test
    fun `handles each record and acknowledges it`() = runBlocking {
        val first = record()
        val second = record()
        polls(listOf(first, second))

        assertEquals(Subscription.Run(2, failed = false), subscription().runOnce())

        assertEquals(listOf(first, second).map { it.event.unwrap() }, handled)
        coVerifyCalled { consumer.acknowledge(first) }
        coVerifyCalled { consumer.acknowledge(second) }
    }

    @Test
    fun `handles each event with the correlation ID it was published with or a new one if it has none`() = runBlocking {
        val correlationId = CorrelationId.random()
        val requested = record(correlationId = correlationId)
        val unrequested = record()
        val handledFor = mutableMapOf<InventoryIntegrationEvent, CorrelationId?>()
        before = { event -> handledFor[event] = currentCoroutineContext()[CorrelationId] }
        polls(listOf(requested, unrequested))

        val _ = subscription().runOnce()

        assertEquals(correlationId, handledFor[requested.event.unwrap()])
        assertNotNull(handledFor[unrequested.event.unwrap()])
        assertNotEquals(correlationId, handledFor[unrequested.event.unwrap()])
    }

    @Test
    fun `handles each event as the actor it was published for or as the subscription if it names none`() = runBlocking {
        val shopper = Actor.Shopper(ShopperId.random())
        val requested = record(actor = shopper)
        val unrequested = record()
        val handledFor = mutableMapOf<InventoryIntegrationEvent, Pair<Actor?, Via?>>()
        before = { event -> handledFor[event] = currentCoroutineContext()[Actor] to currentCoroutineContext()[Via] }
        polls(listOf(requested, unrequested))

        val _ = subscription().runOnce()

        assertEquals(shopper to Via("test"), handledFor[requested.event.unwrap()])
        assertEquals(Actor.Process("test") to Via("test"), handledFor[unrequested.event.unwrap()])
    }

    @Test
    fun `stops at a failing record and asks for it again without handling the rest of its partition`() = runBlocking {
        val stuck = record()
        val after = record()
        failing.add(stuck.event.unwrap())
        polls(listOf(stuck, after))

        assertEquals(Subscription.Run(0, failed = true), subscription().runOnce())

        assertEquals(emptyList(), handled)
        coVerifyCalled { consumer.retryLater(stuck, "Refused") }
        coVerifyCalled(times = 0) { consumer.acknowledge(any()) }
    }

    @Test
    fun `a failure holds up only its own partition`() = runBlocking {
        val stuck = record()
        val other = record()
        failing.add(stuck.event.unwrap())
        polls(listOf(stuck), listOf(other))

        assertEquals(Subscription.Run(1, failed = true), subscription().runOnce())

        assertEquals(listOf(other.event.unwrap()), handled)
        coVerifyCalled { consumer.acknowledge(other) }
    }

    @Test
    fun `a slow event holds up only its own partition`() = runBlocking {
        val slow = record()
        val other = record()
        // Each waits for the other: the other event until the slow one has begun, and the slow one
        // until the other has been handled. Handled one partition after another, neither could.
        var slowBegan = false
        before = { event ->
            withTimeout(5.seconds) {
                if (event == slow.event.unwrap()) {
                    slowBegan = true
                    while (other.event.unwrap() !in handled) {
                        delay(10)
                    }
                }
                else {
                    while (!slowBegan) {
                        delay(10)
                    }
                }
            }
        }
        polls(listOf(slow), listOf(other))

        assertEquals(Subscription.Run(2, failed = false), subscription().runOnce())
        assertEquals(listOf(other, slow).map { it.event.unwrap() }, handled)
    }

    @Test
    fun `each partition's events are handled in order while partitions run together`() = runBlocking {
        val first = List(5) { record() }
        val second = List(5) { record() }
        // Each waits a moment, so the partitions' events interleave as they're handled
        before = { delay(5) }
        polls(first, second)

        val _ = subscription().runOnce()

        assertEquals(first.map { it.event.unwrap() }, handled.filter { event -> first.any { it.event.unwrap() == event } })
        assertEquals(second.map { it.event.unwrap() }, handled.filter { event -> second.any { it.event.unwrap() == event } })
    }

    @Test
    fun `a record the log sets aside is reported and recorded as a dead letter`() = runBlocking {
        val poison = record()
        failing.add(poison.event.unwrap())
        val setAside = EventDeadLettered(at, group = "test", poison, attempts = 3, lastError = "Refused")
        coEvery { consumer.retryLater(poison, "Refused") } returns setAside
        polls(listOf(poison))

        val _ = subscription().runOnce()

        assertEquals(listOf(setAside), deadLettered)
        coVerifyCalled { serviceLog.recordEvent(setAside) }
    }

    @Test
    fun `a dead letter that can't be recorded is still reported`() = runBlocking {
        val poison = record()
        failing.add(poison.event.unwrap())
        val setAside = EventDeadLettered(at, group = "test", poison, attempts = 3, lastError = "Refused")
        coEvery { consumer.retryLater(poison, "Refused") } returns setAside
        val failure = IllegalStateException("Down")
        polls(listOf(poison))

        val _ = subscription(deadLetters = { throw failure }).runOnce()

        coVerifyCalled { serviceLog.recordEvent(setAside) }
        coVerifyCalled { serviceLog.recordEvent(DeadLetterRecordFailed(at, "test", poison, failure)) }
    }

    @Test
    fun `cancellation while recording a dead letter gets through`() = runBlocking {
        val poison = record()
        failing.add(poison.event.unwrap())
        coEvery { consumer.retryLater(poison, "Refused") } returns EventDeadLettered(at, group = "test", poison, attempts = 3, lastError = "Refused")
        polls(listOf(poison))

        val _ = assertFailsWith<CancellationException> { subscription(deadLetters = { throw CancellationException("Stopped") }).runOnce() }
    }

    @Test
    fun `replaying handles the record at a position again without touching the group`() = runBlocking {
        val replayed = record()
        every { log.positionOf("p0@3") } returns replayed.position
        coEvery { log.read(replayed.position) } returns replayed

        assertEquals(Ok(Unit), subscription().replay("p0@3"))

        assertEquals(listOf(replayed.event.unwrap()), handled)
        coVerifyCalled(times = 0) { consumer.acknowledge(any()) }
        coVerifyCalled(times = 0) { consumer.retryLater(any(), any()) }
    }

    @Test
    fun `a replay that fails says why and isn't tried again`() = runBlocking {
        val replayed = record()
        failing.add(replayed.event.unwrap())
        every { log.positionOf("p0@3") } returns replayed.position
        coEvery { log.read(replayed.position) } returns replayed

        assertEquals(Err(ReplayFailure("Refused")), subscription().replay("p0@3"))
        coVerifyCalled(times = 0) { consumer.retryLater(any(), any()) }
    }

    @Test
    fun `replaying a record the log no longer holds says so`() = runBlocking {
        val position = mockk<LogPosition>()
        every { log.positionOf("p0@3") } returns position
        coEvery { log.read(position) } returns null

        assertEquals(Err(ReplayFailure("inventory no longer holds p0@3")), subscription().replay("p0@3"))
    }

    @Test
    fun `a record that can't be read is tried again like any failure`() = runBlocking {
        val unreadable = record(unreadable = "Unknown event StockVanished")
        polls(listOf(unreadable))

        assertEquals(Subscription.Run(0, failed = true), subscription().runOnce())

        assertEquals(emptyList(), handled)
        coVerifyCalled { consumer.retryLater(unreadable, EventDecodeFailed("Unknown event StockVanished").toString()) }
    }

    @Test
    fun `a handler that throws is reported and tried again`() = runBlocking {
        val thrown = record()
        val bug = IllegalStateException("Bug")
        polls(listOf(thrown))
        val subscription = Subscription("test", log, serviceLog, clock = { at }) { throw bug }

        assertEquals(Subscription.Run(0, failed = true), subscription.runOnce())

        coVerifyCalled { serviceLog.recordEvent(SubscriptionHandlerFailed(at, "test", thrown, bug)) }
        coVerifyCalled { consumer.retryLater(thrown, bug.toString()) }
    }

    @Test
    fun `when running a failed poll is reported and it carries on`() = runBlocking {
        val arrived = record()
        val restarting = IllegalStateException("The broker is restarting")
        coEvery { consumer.poll(any(), any()) } throws restarting andThen listOf(listOf(arrived)) andThen emptyList()

        val job = subscription().launchIn(this)
        withTimeout(5.seconds) {
            while (handled != listOf(arrived.event.unwrap())) {
                delay(5)
            }
        }
        job.cancel()

        // Coroutines can hand on a copy of what was thrown, so it's matched by its message
        coVerifyCalled { serviceLog.recordEvent(match { it is SubscriptionRunFailed && it.cause.message == restarting.message }) }
    }
}
