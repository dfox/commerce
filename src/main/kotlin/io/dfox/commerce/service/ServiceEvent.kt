package io.dfox.commerce.service

import kotlin.time.Instant

sealed interface ServiceEvent {
    val createdAt: Instant
}

sealed interface ServiceFailure : ServiceEvent {
    val cause: Exception
}
