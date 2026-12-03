package io.dfox.commerce.infrastructure

import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.dfox.commerce.infrastructure.messaging.Via
import io.dfox.commerce.service.Actor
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
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * A run of a periodic job threw, which is a bug or an outage, and it runs again at its next
 * interval.
 *
 * @property createdAt when it threw
 * @property job the job's name
 * @property cause what it threw
 */
data class PeriodicJobFailed(
    override val createdAt: Instant,
    val job: String,
    override val cause: Exception
) : ServiceFailure

/**
 * Background work that runs on a timer, such as expiring carts. No request starts a run, so each is
 * given a [CorrelationId] of its own, which ties together what it does, including its failure if it
 * throws, and the job is its own [Actor], and the [Via] it writes through.
 *
 * @param name the job's name, which its failures and timings are labelled with
 * @param interval how long it waits before each run
 * @param serviceLog where a run that throws is reported
 * @param clock the time, which a failure is reported at
 * @param meters where each run is timed, labelled by the job and whether it `ran` or `failed`
 * @param run the work
 */
class PeriodicJob(
    private val name: String,
    private val interval: Duration,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now,
    private val meters: MeterRegistry = CompositeMeterRegistry(),
    private val run: suspend () -> Unit
) {
    /**
     * Starts running the job, until a scope is cancelled. Each run waits its interval first, so a
     * failed run needs no pause of its own.
     *
     * @param scope the scope it runs in
     * @return the job it runs in
     */
    fun launchIn(scope: CoroutineScope): Job =
        scope.launch(Dispatchers.Default) {
            // The latest run's, so that a run that throws is reported as part of it
            var work = workOfRun()
            keepRunning(
                pause = Duration.ZERO,
                report = { e -> withContext(work) { serviceLog.recordEvent(PeriodicJobFailed(clock(), name, cause = e)) } }
            ) {
                delay(interval)
                work = workOfRun()
                val started = System.nanoTime()
                try {
                    withContext(work) { run() }
                    record("ran", started)
                } catch (e: Exception) {
                    if (e !is CancellationException) {
                        record("failed", started)
                    }
                    throw e
                }
            }
        }

    /** What a new run does its work as: a correlation ID of its own, with the job as its actor and via */
    private fun workOfRun(): CoroutineContext = CorrelationId.random() + Actor.Process(name) + Via(name)

    /** Times a run that started at [started], labelled with its [outcome] */
    private fun record(outcome: String, started: Long) =
        Timer.builder(RUNS).tags("job", name, "outcome", outcome).register(meters).record(System.nanoTime() - started, TimeUnit.NANOSECONDS)

    private companion object {
        /** How long each run of a job took */
        const val RUNS = "commerce.jobs"
    }
}
