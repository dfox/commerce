package io.dfox.commerce.service

import kotlin.time.Instant

sealed interface CheckoutServiceEvent : ServiceEvent

data class ReservationsExpired(
    override val createdAt: Instant,
    val expired: Int
): CheckoutServiceEvent
