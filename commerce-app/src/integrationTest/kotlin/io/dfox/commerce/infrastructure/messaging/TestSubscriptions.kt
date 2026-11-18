package io.dfox.commerce.infrastructure.messaging

import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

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
