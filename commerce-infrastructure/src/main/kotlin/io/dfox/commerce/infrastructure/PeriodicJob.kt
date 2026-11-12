package io.dfox.commerce.infrastructure

import io.dfox.commerce.service.ServiceFailure
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.now
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Instant

/** A run of the periodic job [job] threw, which is a bug or an outage, and it runs again at its next interval */
data class PeriodicJobFailed(
    override val createdAt: Instant,
    val job: String,
    override val cause: Exception
) : ServiceFailure

/** Runs [run] every [interval], as [name], reporting a run that throws to [serviceLog] */
class PeriodicJob(
    private val name: String,
    private val interval: Duration,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now,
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
                run()
            }
        }
}
