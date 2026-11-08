package io.dfox.commerce.service

import kotlin.time.Instant

interface ServiceEvent {
    val createdAt: Instant
}

interface ServiceFailure : ServiceEvent {
    val cause: Exception
}
