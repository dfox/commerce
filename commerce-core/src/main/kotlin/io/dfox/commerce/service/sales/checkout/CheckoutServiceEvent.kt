package io.dfox.commerce.service.sales.checkout

import kotlin.time.Instant
import io.dfox.commerce.service.ServiceEvent

sealed interface CheckoutServiceEvent : ServiceEvent

data class CheckoutsExpired(
    override val createdAt: Instant,
    val expired: Int
): CheckoutServiceEvent
