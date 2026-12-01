package io.dfox.commerce.service

import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Reads the clock, which nothing else in the domain or the services does, so that tests can set
 * the time. Services take it as their default `clock`.
 *
 * @return the time now
 */
fun now(): Instant {
    return Clock.System.now()
}
