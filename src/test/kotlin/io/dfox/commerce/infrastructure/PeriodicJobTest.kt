package io.dfox.commerce.infrastructure

import io.dfox.commerce.service.CartSnapshotsUpdated
import io.dfox.commerce.service.ReservationExpiryFailed
import io.dfox.commerce.service.ServiceEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class PeriodicJobTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    @Test
    fun testRunsRepeatedlyUntilCancelled() = runBlocking {
        val runs = AtomicInteger()
        val ranAgain = CompletableDeferred<Unit>()
        val periodic = PeriodicJob(1.milliseconds) {
            if (runs.incrementAndGet() == 3) {
                ranAgain.complete(Unit)
            }
            emptyList()
        }

        val job = periodic.launchIn(this)
        withTimeout(10.seconds) { ranAgain.await() }
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
    }

    @Test
    fun testPublishesWhatARunReturns() = runBlocking {
        val updated = CartSnapshotsUpdated(at, 1)
        val failed = ReservationExpiryFailed(at, IllegalStateException("Failed"))
        val periodic = PeriodicJob(1.milliseconds) { listOf(updated, failed) }

        val job = periodic.launchIn(this)
        val published = withTimeout(10.seconds) { periodic.events.take(2).toList() }
        job.cancel()

        assertEquals(listOf<ServiceEvent>(updated, failed), published)
    }

    @Test
    fun testPublishesNothingForARunWithNothingToDo() = runBlocking {
        val ran = CompletableDeferred<Unit>()
        val periodic = PeriodicJob(1.milliseconds) {
            ran.complete(Unit)
            emptyList()
        }

        val job = periodic.launchIn(this)
        withTimeout(10.seconds) { ran.await() }
        job.cancel()

        assertEquals(emptyList(), periodic.events.replayCache)
    }
}
