package io.dfox.commerce.infrastructure

import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.dfox.commerce.service.ServiceFailure
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.now
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Instant

/** A run of the periodic job [job] threw, which is a bug or an outage, and it runs again at its next interval */
data class PeriodicJobFailed(
    override val createdAt: Instant,
    val job: String,
    override val cause: Exception
) : ServiceFailure

/**
 * Runs [run] every [interval], as [name], reporting a run that throws to [serviceLog]. Each run is
 * timed on [meters], labelled by the job and whether it `ran` or `failed`. No request starts a
 * run, so each is given a [CorrelationId] of its own, which ties together what it does.
 */
class PeriodicJob(
    private val name: String,
    private val interval: Duration,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now,
    // Records nothing unless the node hands in a registry, as tests needn't
    private val meters: MeterRegistry = CompositeMeterRegistry(),
    private val run: suspend () -> Unit
) {
    fun launchIn(scope: CoroutineScope): Job =
        scope.launch(Dispatchers.Default) {
            // Each step waits its interval first, so a failed run needs no pause of its own
            keepRunning(
                pause = Duration.ZERO,
                report = { e -> serviceLog.recordEvent(PeriodicJobFailed(clock(), name, cause = e)) }
            ) {
                delay(interval)
                val started = System.nanoTime()
                try {
                    withContext(CorrelationId.random()) { run() }
                    record("ran", started)
                } catch (e: Exception) {
                    if (e !is CancellationException) {
                        record("failed", started)
                    }
                    throw e
                }
            }
        }

    private fun record(outcome: String, started: Long) =
        Timer.builder(RUNS).tags("job", name, "outcome", outcome).register(meters).record(System.nanoTime() - started, TimeUnit.NANOSECONDS)

    private companion object {
        /** How long each run of a job took */
        const val RUNS = "commerce.jobs"
    }
}
