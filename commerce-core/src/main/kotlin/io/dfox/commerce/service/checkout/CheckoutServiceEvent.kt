package io.dfox.commerce.service.checkout

import kotlin.time.Instant
import io.dfox.commerce.service.ServiceEvent

sealed interface CheckoutServiceEvent : ServiceEvent

data class ReservationsExpired(
    override val createdAt: Instant,
    val expired: Int
): CheckoutServiceEvent
