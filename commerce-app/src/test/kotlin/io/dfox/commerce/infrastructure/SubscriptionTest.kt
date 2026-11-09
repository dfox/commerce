package io.dfox.commerce.infrastructure

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.service.ServiceError
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class SubscriptionTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val outbox = InMemoryOutbox<InventoryIntegrationEvent>("inventory")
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

    private fun subscription(maxAttempts: Int = 3) =
        Subscription(
            name = "test",
            log = outbox,
            pollInterval = 50.milliseconds,
            retryDelay = 1.milliseconds,
            maxAttempts = maxAttempts,
            clock = { at }
        ) {
            handle(it)
        }

    private fun restocked() = StockRestocked(RestockId.random())

    @Test
    fun testHandlesEachEventOnceAndRemembersWhereItGotTo() = runBlocking {
        val first = restocked()
        val second = restocked()
        outbox.append(first)
        val subscription = subscription()

        assertEquals(Subscription.Run(1, stoppedAtFailure = false), subscription.runOnce())
        outbox.append(second)
        assertEquals(Subscription.Run(1, stoppedAtFailure = false), subscription.runOnce())

        assertEquals(listOf<InventoryIntegrationEvent>(first, second), handled)
        assertEquals(2, subscription.status().checkpoint)
        assertEquals(0, subscription.status().behind)
    }

    @Test
    fun testStopsAtAFailingEventAndTriesItAgainWithoutSkippingIt() = runBlocking {
        val stuck = restocked()
        val after = restocked()
        outbox.append(stuck)
        outbox.append(after)
        failing.add(stuck)
        val subscription = subscription()

        assertEquals(Subscription.Run(0, stoppedAtFailure = true), subscription.runOnce())
        assertEquals(2, subscription.status().behind)
        assertEquals("Refused", subscription.status().lastError)

        failing.clear()
        val _ = subscription.runOnce()

        assertEquals(listOf<InventoryIntegrationEvent>(stuck, after), handled)
        assertEquals(null, subscription.status().lastError)
    }

    @Test
    fun testParksAnEventThatKeepsFailingSoTheRestCanGoOn() = runBlocking {
        val poison = restocked()
        val after = restocked()
        outbox.append(poison)
        outbox.append(after)
        failing.add(poison)
        val subscription = subscription(maxAttempts = 2)

        val _ = subscription.runOnce()
        val _ = subscription.runOnce()

        assertEquals(listOf<InventoryIntegrationEvent>(after), handled)
        assertEquals(1, subscription.status().parked)
        val parked = assertIs<EventParked>(subscription.problems.replayCache.single())
        assertEquals(poison, parked.event)
        assertEquals(2, parked.attempts)
    }

    @Test
    fun testAHandlerThatThrowsIsReportedAndTriedAgain() = runBlocking {
        outbox.append(restocked())
        var calls = 0
        val subscription = Subscription("throwing", outbox, clock = { at }) {
            calls += 1
            if (calls == 1) throw IllegalStateException("Bug") else Ok(Unit)
        }

        assertEquals(Subscription.Run(0, stoppedAtFailure = true), subscription.runOnce())
        assertEquals(Subscription.Run(1, stoppedAtFailure = false), subscription.runOnce())
        val _ = assertIs<SubscriptionHandlerFailed>(subscription.problems.replayCache.single())
    }

    @Test
    fun testWhenRunningItHandlesEventsAsTheyArrive() = runBlocking {
        val subscription = subscription()
        val job = subscription.launchIn(this)
        val event = restocked()

        outbox.append(event)

        withTimeout(5.seconds) {
            while (handled != listOf(event)) {
                delay(5)
            }
        }
        job.cancel()
    }
}
