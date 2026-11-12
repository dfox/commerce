package io.dfox.commerce.service.sales.cart

import kotlin.time.Instant
import io.dfox.commerce.service.ServiceEvent

sealed interface CartServiceEvent : ServiceEvent

data class CartSnapshotsUpdated(
    override val createdAt: Instant,
    val updated: Int
): CartServiceEvent

data class CartsExpired(
    override val createdAt: Instant,
    val expired: Int
): CartServiceEvent
