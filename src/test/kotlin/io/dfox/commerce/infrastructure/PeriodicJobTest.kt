package io.dfox.commerce.infrastructure

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class PeriodicJobTest {

    @Test
    fun testRunsRepeatedlyUntilCancelled() = runBlocking {
        val runs = AtomicInteger()
        val ranAgain = CompletableDeferred<Unit>()
        val periodic = PeriodicJob(1.milliseconds) {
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
}
