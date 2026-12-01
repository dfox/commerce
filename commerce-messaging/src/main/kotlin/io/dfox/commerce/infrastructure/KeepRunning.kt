package io.dfox.commerce.infrastructure

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.time.Duration

/**
 * Runs a step again and again until the coroutine is cancelled.
 *
 * A step that throws, such as when a broker restarts, is reported and run again after a pause,
 * since a loop that ended would stop its work for good while the server carried on serving. A
 * report that throws as well is dropped, because keeping the loop going matters more than one
 * report of why it stumbled.
 *
 * @param pause how long to wait after a step throws
 * @param report what to do with what a step threw
 * @param step the work to run each time
 * @return never, since it only ends by being cancelled
 */
suspend fun keepRunning(pause: Duration, report: suspend (Exception) -> Unit, step: suspend () -> Unit): Nothing {
    while (true) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            try {
                report(e)
            } catch (reportFailure: CancellationException) {
                throw reportFailure
            } catch (_: Exception) {
            }
            delay(pause)
        }
    }
}
