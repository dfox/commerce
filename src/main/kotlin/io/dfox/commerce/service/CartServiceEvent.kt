package io.dfox.commerce.service

import kotlin.time.Instant

sealed interface CartServiceEvent : ServiceEvent

data class CartSnapshotsUpdated(
    override val createdAt: Instant,
    val updated: Int
): CartServiceEvent
