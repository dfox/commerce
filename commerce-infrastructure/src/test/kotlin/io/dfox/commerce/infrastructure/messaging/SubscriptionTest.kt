package io.dfox.commerce.infrastructure.messaging

import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.backoffice.ReplayFailure
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class SubscriptionTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val handled = mutableListOf<InventoryIntegrationEvent>()
    private val failing = mutableSetOf<InventoryIntegrationEvent>()

    // What the handler does first for each event, such as waiting for another to be handled
    private var before: suspend (InventoryIntegrationEvent) -> Unit = {}

    private data object Refused : ServiceError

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

    /** Two keys whose events go to different partitions of [log] */
    private fun keysInTwoPartitions(): Pair<String, String> =
        ('a'..'z').map { it.toString() }.let { keys ->
            keys.first() to keys.first { log.streamOfKey(it) != log.streamOfKey(keys.first()) }
        }

    // Keys that tests give events, so that two can share one, or go to partitions a test knows
    private val keys = mutableMapOf<InventoryIntegrationEvent, String>()

    private val servers = mutableListOf<TestServers>()

    @AfterTest
    fun closeServers() = servers.forEach { it.close() }

    // Each on servers of its own, where a failed record can be tried again straight away
    private fun log(maxAttempts: Int = 3) =
        TestServers(retryDelay = Duration.ZERO, maxAttempts = maxAttempts, clock = { at })
            .also { servers.add(it) }
            .log(TopicSpec<InventoryIntegrationEvent>(TopicSpecs.inventory.name) { event -> keys[event] ?: event.key })

    private val log = log()

    private val serviceLog = RecordingServiceLog()

    private val deadLettered = mutableListOf<EventDeadLettered>()

    private fun subscription(log: EventLog<InventoryIntegrationEvent> = this.log) =
        Subscription(
            name = "test",
            log,
            serviceLog,
            deadLetters = { deadLettered.add(it) },
            pollInterval = 50.milliseconds,
            clock = { at }
        ) {
            handle(it)
        }

    private fun restocked() = StockRestocked(RestockId.random())

    /** Puts [event] in [log] under [key], which is the event's own unless a test needs two to share one */
    private suspend fun publish(
        event: InventoryIntegrationEvent,
        key: String = event.key,
        log: EventLog<InventoryIntegrationEvent> = this.log
    ) {
        keys[event] = key
        log.publish(event)
    }

    @Test
    fun testHandlesEachEventOnceAndRemembersWhereItGotTo() = runBlocking {
        val first = restocked()
        val second = restocked()
        publish(first)
        val subscription = subscription()

        assertEquals(Subscription.Run(1, failed = false), subscription.runWhenReady())
        publish(second)
        assertEquals(Subscription.Run(1, failed = false), subscription.runWhenReady())
        assertEquals(Subscription.Run(0, failed = false), subscription.runWhenReady())

        assertEquals(listOf<InventoryIntegrationEvent>(first, second), handled)
        assertEquals(0, subscription.progress().backlog)
        assertEquals(2, subscription.progress().partitions.sumOf { it.handled })
    }

    @Test
    fun testHandlesEachEventWithTheCorrelationIdItWasPublishedWithOrANewOneIfItHasNone() = runBlocking {
        val requested = restocked()
        val unrequested = restocked()
        val correlationId = CorrelationId.random()
        val handledFor = mutableMapOf<InventoryIntegrationEvent, CorrelationId?>()
        before = { event -> handledFor[event] = currentCoroutineContext()[CorrelationId] }
        withContext(correlationId) { publish(requested, key = "same") }
        publish(unrequested, key = "same")

        subscription().runUntilSettled()

        assertEquals(correlationId, handledFor[requested])
        assertNotNull(handledFor[unrequested])
        assertNotEquals(correlationId, handledFor[unrequested])
    }

    @Test
    fun testStopsAtAFailingEventAndTriesItAgainWithoutSkippingIt() = runBlocking {
        val stuck = restocked()
        val after = restocked()
        publish(stuck, key = "same")
        publish(after, key = "same")
        failing.add(stuck)
        val subscription = subscription()

        assertEquals(Subscription.Run(0, failed = true), subscription.runWhenReady())
        assertEquals(2, subscription.progress().backlog)
        assertEquals("Refused", subscription.progress().lastError)

        failing.clear()
        val _ = subscription.runWhenReady()

        assertEquals(listOf<InventoryIntegrationEvent>(stuck, after), handled)
        assertEquals(null, subscription.progress().lastError)
    }

    @Test
    fun testAFailureHoldsUpOnlyEventsWithTheSameKey() = runBlocking {
        val stuck = restocked()
        val other = restocked()
        // Two keys in different partitions, which a poll may bring one at a time
        val (stuckKey, otherKey) = keysInTwoPartitions()
        publish(stuck, key = stuckKey)
        publish(other, key = otherKey)
        failing.add(stuck)
        val subscription = subscription()

        withTimeout(10.seconds) {
            while (other !in handled) {
                val _ = subscription.runWhenReady()
            }
        }

        assertEquals(listOf<InventoryIntegrationEvent>(other), handled)
        // Still waiting to be tried again
        assertEquals(1, subscription.progress().backlog)
    }

    @Test
    fun testASlowEventHoldsUpOnlyItsOwnPartition() = runBlocking {
        val slow = restocked()
        val other = restocked()
        val (slowKey, otherKey) = keysInTwoPartitions()
        publish(slow, key = slowKey)
        publish(other, key = otherKey)
        // Each waits for the other: the other event until the slow one has begun, and the slow one
        // until the other has been handled. Handled one partition after another, neither could.
        var slowBegan = false
        before = { event ->
            withTimeout(5.seconds) {
                if (event == slow) {
                    slowBegan = true
                    while (other !in handled) {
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
        val subscription = subscription()
        withTimeout(10.seconds) {
            while (subscription.progress().backlog < 2) {
                delay(10)
            }
        }

        val run = subscription.runOnce(wait = 1.seconds)

        assertEquals(Subscription.Run(2, failed = false), run)
        assertEquals(listOf<InventoryIntegrationEvent>(other, slow), handled)
    }

    @Test
    fun testEachPartitionsEventsAreHandledInOrderWhilePartitionsRunTogether() = runBlocking {
        val (firstKey, secondKey) = keysInTwoPartitions()
        val first = List(5) { restocked() }
        val second = List(5) { restocked() }
        first.zip(second).forEach { (a, b) ->
            publish(a, key = firstKey)
            publish(b, key = secondKey)
        }
        // Each waits a moment, so the partitions' events interleave as they're handled
        before = { delay(5) }
        val subscription = subscription()

        withTimeout(10.seconds) {
            while (handled.size < 10) {
                val _ = subscription.runWhenReady()
            }
        }

        assertEquals(first, handled.filter { it in first })
        assertEquals(second, handled.filter { it in second })
    }

    @Test
    fun testTheLogSetsAsideAnEventThatKeepsFailingSoTheRestCanGoOn() = runBlocking {
        val log = log(maxAttempts = 2)
        val poison = restocked()
        val after = restocked()
        publish(poison, key = "same", log)
        publish(after, key = "same", log)
        failing.add(poison)
        val subscription = subscription(log)

        val _ = subscription.runWhenReady()
        val _ = subscription.runWhenReady()
        val _ = subscription.runWhenReady()

        assertEquals(listOf<InventoryIntegrationEvent>(after), handled)
        val deadLetter = deadLettered.single()
        assertEquals(deadLetter, serviceLog.events.single())
        assertEquals(poison, deadLetter.record.event.unwrap())
        assertEquals(2, deadLetter.attempts)
    }

    @Test
    fun testADeadLetterThatCantBeRecordedIsStillReportedAndTheRestGoOn() = runBlocking {
        val log = log(maxAttempts = 1)
        val poison = restocked()
        val after = restocked()
        publish(poison, key = "same", log)
        publish(after, key = "same", log)
        failing.add(poison)
        val subscription = Subscription("unrecorded", log, serviceLog, deadLetters = { throw IllegalStateException("Down") }) {
            handle(it)
        }

        val _ = subscription.runWhenReady()
        val _ = subscription.runWhenReady()

        assertEquals(listOf<InventoryIntegrationEvent>(after), handled)
        assertEquals(listOf(EventDeadLettered::class, DeadLetterRecordFailed::class), serviceLog.events.map { it::class })
    }

    @Test
    fun testReplayingHandlesTheRecordAtAPositionAgainWithoutMovingTheGroup() = runBlocking {
        val event = restocked()
        val position = log.publish(event)
        val subscription = subscription()
        val _ = subscription.runWhenReady()

        assertEquals(Ok(Unit), subscription.replay(position.encoded()))

        assertEquals(listOf<InventoryIntegrationEvent>(event, event), handled)
        assertEquals(0, subscription.progress().backlog)
    }

    @Test
    fun testAReplayThatFailsSaysWhyAndIsntTriedAgain() = runBlocking {
        val event = restocked()
        val position = log.publish(event)
        failing.add(event)
        val subscription = subscription()

        assertEquals(Err(ReplayFailure("Refused")), subscription.replay(position.encoded()))
        // The group hasn't reached it, and hasn't heard of the failure
        assertEquals(1, subscription.progress().backlog)
        assertEquals(null, subscription.progress().lastError)
    }

    @Test
    fun testARecordThatCantBeReadIsTriedAgainLikeAnyFailure() = runBlocking {
        publish(restocked(), key = "unreadable")
        val subscription = subscription(UnreadableRecordLog(log, key = "unreadable", reason = "Unknown event StockVanished"))

        assertEquals(Subscription.Run(0, failed = true), subscription.runWhenReady())
        assertEquals(EventDecodeFailed("Unknown event StockVanished").toString(), subscription.progress().lastError)
        assertEquals(emptyList(), handled)
    }

    @Test
    fun testAHandlerThatThrowsIsReportedAndTriedAgain() = runBlocking {
        publish(restocked())
        var calls = 0
        val subscription = Subscription("throwing", log, serviceLog, clock = { at }) {
            calls += 1
            if (calls == 1) throw IllegalStateException("Bug") else Ok(Unit)
        }

        assertEquals(Subscription.Run(0, failed = true), subscription.runWhenReady())
        assertEquals(Subscription.Run(1, failed = false), subscription.runWhenReady())
        val _ = assertIs<SubscriptionHandlerFailed>(serviceLog.events.single())
    }

    /** Simulates the broker failing the first poll, as when it restarts */
    private class FirstPollFails<E : Any>(private val delegate: EventLog<E>) : EventLog<E> by delegate {
        override fun consumer(group: String): EventConsumer<E> {
            val consumer = delegate.consumer(group)
            var failed = false
            return object : EventConsumer<E> by consumer {
                override suspend fun poll(max: Int, wait: Duration): List<List<LogRecord<E>>> {
                    if (!failed) {
                        failed = true
                        throw IllegalStateException("The broker is restarting")
                    }
                    return consumer.poll(max, wait)
                }
            }
        }
    }

    @Test
    fun testWhenRunningAFailedPollIsReportedAndItCarriesOn() = runBlocking {
        val job = subscription(FirstPollFails(log)).launchIn(this)
        val event = restocked()

        publish(event)

        withTimeout(5.seconds) {
            while (handled != listOf(event)) {
                delay(5)
            }
        }
        job.cancel()
        val _ = assertIs<SubscriptionRunFailed>(serviceLog.events.single())
    }

    @Test
    fun testWhenRunningItHandlesEventsAsTheyArrive() = runBlocking {
        val subscription = subscription()
        val job = subscription.launchIn(this)
        val event = restocked()

        publish(event)

        withTimeout(5.seconds) {
            while (handled != listOf(event)) {
                delay(5)
            }
        }
        job.cancel()
    }
}
