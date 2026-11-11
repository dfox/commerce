package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.service.ServiceError
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class SubscriptionTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val handled = mutableListOf<InventoryIntegrationEvent>()
    private val failing = mutableSetOf<InventoryIntegrationEvent>()

    private data object Refused : ServiceError

    /** Handles every event, unless it's one of [failing] */
    private suspend fun handle(event: InventoryIntegrationEvent): Result<Unit, ServiceError> =
        if (event in failing) {
            Err(Refused)
        }
        else {
            handled.add(event)
            Ok(Unit)
        }

    // Keys that tests give events, so that two can share one, or go to partitions a test knows
    private val keys = mutableMapOf<InventoryIntegrationEvent, String>()

    // A failed record can be tried again straight away
    private fun log(maxAttempts: Int = 3) =
        InMemoryEventLog(
            TopicSpec<InventoryIntegrationEvent>("inventory") { event -> keys[event] ?: event.key },
            retryDelay = Duration.ZERO,
            maxAttempts = maxAttempts,
            clock = { at }
        )

    private val log = log()

    private val serviceLog = RecordingServiceLog()

    private fun subscription(log: EventLog<InventoryIntegrationEvent> = this.log) =
        Subscription(
            name = "test",
            log,
            serviceLog,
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

        assertEquals(Subscription.Run(1, failed = false), subscription.runOnce())
        publish(second)
        assertEquals(Subscription.Run(1, failed = false), subscription.runOnce())
        assertEquals(Subscription.Run(0, failed = false), subscription.runOnce())

        assertEquals(listOf<InventoryIntegrationEvent>(first, second), handled)
        assertEquals(0, subscription.status().backlog)
        assertEquals(2, subscription.status().partitions.sumOf { it.handled })
    }

    @Test
    fun testStopsAtAFailingEventAndTriesItAgainWithoutSkippingIt() = runBlocking {
        val stuck = restocked()
        val after = restocked()
        publish(stuck, key = "same")
        publish(after, key = "same")
        failing.add(stuck)
        val subscription = subscription()

        assertEquals(Subscription.Run(0, failed = true), subscription.runOnce())
        assertEquals(2, subscription.status().backlog)
        assertEquals("Refused", subscription.status().lastError)

        failing.clear()
        val _ = subscription.runOnce()

        assertEquals(listOf<InventoryIntegrationEvent>(stuck, after), handled)
        assertEquals(null, subscription.status().lastError)
    }

    @Test
    fun testAFailureHoldsUpOnlyEventsWithTheSameKey() = runBlocking {
        val stuck = restocked()
        val other = restocked()
        // "a" and "b" hash to different partitions of two
        publish(stuck, key = "a")
        publish(other, key = "b")
        failing.add(stuck)

        assertEquals(Subscription.Run(1, failed = true), subscription().runOnce())
        assertEquals(listOf<InventoryIntegrationEvent>(other), handled)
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

        val _ = subscription.runOnce()
        val _ = subscription.runOnce()
        val _ = subscription.runOnce()

        assertEquals(listOf<InventoryIntegrationEvent>(after), handled)
        assertEquals(1, subscription.status().deadLetters)
        val deadLetter = assertIs<EventDeadLettered>(serviceLog.events.single())
        assertEquals(poison, deadLetter.record.event.unwrap())
        assertEquals(2, deadLetter.attempts)
    }

    @Test
    fun testARecordThatCantBeReadIsTriedAgainLikeAnyFailure() = runBlocking {
        publish(restocked(), key = "unreadable")
        val subscription = subscription(UnreadableRecordLog(log, key = "unreadable", reason = "Unknown event StockVanished"))

        assertEquals(Subscription.Run(0, failed = true), subscription.runOnce())
        assertEquals(EventDecodeFailed("Unknown event StockVanished").toString(), subscription.status().lastError)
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

        assertEquals(Subscription.Run(0, failed = true), subscription.runOnce())
        assertEquals(Subscription.Run(1, failed = false), subscription.runOnce())
        val _ = assertIs<SubscriptionHandlerFailed>(serviceLog.events.single())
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
