package io.dfox.commerce.service.sales.cart

import kotlin.time.Instant
import io.dfox.commerce.service.ServiceEvent

sealed interface CartServiceEvent : ServiceEvent

data class CartsExpired(
    override val createdAt: Instant,
    val expired: Int
): CartServiceEvent
