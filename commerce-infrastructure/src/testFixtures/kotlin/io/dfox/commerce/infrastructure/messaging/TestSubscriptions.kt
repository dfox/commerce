package io.dfox.commerce.infrastructure.messaging

import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Runs once there's something to do, for a test that checks what one run does: the first run that
 * handles something or fails, or one that handles nothing if the subscription has no backlog. A
 * poll can come back empty while a record is still on its way, which a log in memory never did.
 */
suspend fun Subscription<*>.runWhenReady(): Subscription.Run =
    withTimeout(10.seconds) {
        var run = runOnce(wait = POLL_WAIT)
        while (run.handled == 0 && !run.failed && progress().backlog > 0) {
            run = runOnce(wait = POLL_WAIT)
        }
        run
    }

/** Runs until there's no backlog, or a run fails, for a test that only needs what's ready handled */
suspend fun Subscription<*>.runUntilSettled() {
    withTimeout(10.seconds) {
        while (progress().backlog > 0 && !runOnce(wait = POLL_WAIT).failed) {
            continue
        }
    }
}

// Long enough for a record on its way to arrive, and short enough not to slow a test that has none
private val POLL_WAIT = 100.milliseconds
