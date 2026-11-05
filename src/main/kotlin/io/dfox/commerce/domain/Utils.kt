package io.dfox.commerce.domain

import kotlin.time.Clock
import kotlin.time.Instant

fun now(): Instant {
    return Clock.System.now()
}
