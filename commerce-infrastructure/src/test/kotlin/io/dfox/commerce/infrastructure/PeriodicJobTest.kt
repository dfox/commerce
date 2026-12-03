package io.dfox.commerce.infrastructure

import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.dfox.commerce.service.ServiceLog
import io.mockk.mockk
import io.mockk.coEvery
import io.dfox.commerce.infrastructure.messaging.Via
import io.dfox.commerce.service.Actor
import io.dfox.commerce.service.RecordingServiceLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.awaitCancellation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class PeriodicJobTest {

    @Test
    fun `runs repeatedly until cancelled`() = runBlocking {
        val runs = AtomicInteger()
        val ranAgain = CompletableDeferred<Unit>()
        val periodic = PeriodicJob("test", 1.milliseconds, RecordingServiceLog()) {
            if (runs.incrementAndGet() == 3) {
                ranAgain.complete(Unit)
            }
        }

        val job = periodic.launchIn(this)
        withTimeout(10.seconds) { ranAgain.await() }
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
    }

    @Test
    fun `a run that throws is reported and it runs again`() = runBlocking {
        val runs = AtomicInteger()
        val ranAgain = CompletableDeferred<Unit>()
        val serviceLog = RecordingServiceLog()
        val periodic = PeriodicJob("test", 1.milliseconds, serviceLog) {
            if (runs.incrementAndGet() == 1) {
                throw IllegalStateException("The store is unreachable")
            }
            ranAgain.complete(Unit)
        }

        val job = periodic.launchIn(this)
        withTimeout(10.seconds) { ranAgain.await() }
        job.cancel()
        job.join()

        val failure = assertIs<PeriodicJobFailed>(serviceLog.events.single())
        assertEquals("test", failure.job)
    }
    @Test
    fun `a run that throws is reported with the run's own correlation ID`() = runBlocking {
        val ranFor = CompletableDeferred<CorrelationId?>()
        val reportedFor = CompletableDeferred<CorrelationId?>()
        val serviceLog = mockk<ServiceLog>()
        coEvery { serviceLog.recordEvent(any()) } coAnswers { val _ = reportedFor.complete(currentCoroutineContext()[CorrelationId]) }
        val periodic = PeriodicJob("test", 1.milliseconds, serviceLog) {
            val _ = ranFor.complete(currentCoroutineContext()[CorrelationId])
            throw IllegalStateException("The store is unreachable")
        }

        val job = periodic.launchIn(this)
        val reported = withTimeout(10.seconds) { reportedFor.await() }
        job.cancel()
        job.join()

        assertNotNull(reported)
        assertEquals(ranFor.await(), reported)
    }

    @Test
    fun `each run has a correlation ID of its own`() = runBlocking {
        val correlationIds = CopyOnWriteArrayList<CorrelationId?>()
        val ranTwice = CompletableDeferred<Unit>()
        val periodic = PeriodicJob("test", 1.milliseconds, RecordingServiceLog()) {
            correlationIds.add(currentCoroutineContext()[CorrelationId])
            if (correlationIds.size == 2) {
                ranTwice.complete(Unit)
            }
        }

        val job = periodic.launchIn(this)
        withTimeout(10.seconds) { ranTwice.await() }
        job.cancel()
        job.join()

        correlationIds.forEach { assertNotNull(it) }
        assertEquals(correlationIds.size, correlationIds.toSet().size)
    }

    @Test
    fun `each run is the job's own as its actor and via`() = runBlocking {
        val ran = CompletableDeferred<Pair<Actor?, Via?>>()
        val periodic = PeriodicJob("cart-expiry", 1.milliseconds, RecordingServiceLog()) {
            ran.complete(currentCoroutineContext()[Actor] to currentCoroutineContext()[Via])
        }

        val job = periodic.launchIn(this)
        val actorAndVia = withTimeout(10.seconds) { ran.await() }
        job.cancel()
        job.join()

        assertEquals(Actor.Process("cart-expiry") to Via("cart-expiry"), actorAndVia)
    }

    @Test
    fun `a run cancelled part way is neither reported nor timed as failed`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val serviceLog = RecordingServiceLog()
        val meters = SimpleMeterRegistry()
        val periodic = PeriodicJob("test", 1.milliseconds, serviceLog, meters = meters) {
            started.complete(Unit)
            awaitCancellation()
        }

        val job = periodic.launchIn(this)
        withTimeout(10.seconds) { started.await() }
        job.cancel()
        job.join()

        assertEquals(emptyList(), serviceLog.events)
        assertNull(meters.find("commerce.jobs").tag("outcome", "failed").timer())
    }
}
