package io.dfox.commerce.service.sales.checkout

import kotlin.time.Instant
import io.dfox.commerce.service.ServiceEvent

sealed interface CheckoutServiceEvent : ServiceEvent

data class CheckoutsExpired(
    override val createdAt: Instant,
    val expired: Int
): CheckoutServiceEvent

/**
 * Checkouts left completing by a request that stopped part way: [completed] had been paid for, so
 * their sale was finished, and [abandoned] hadn't, so they're active again
 */
data class CompletionsRecovered(
    override val createdAt: Instant,
    val completed: Int,
    val abandoned: Int
): CheckoutServiceEvent
