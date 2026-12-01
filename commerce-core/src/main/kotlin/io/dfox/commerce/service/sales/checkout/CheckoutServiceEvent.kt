package io.dfox.commerce.service.sales.checkout

import kotlin.time.Instant
import io.dfox.commerce.service.ServiceEvent

/** Something the checkout service did, which it reports to its [io.dfox.commerce.service.ServiceLog] */
sealed interface CheckoutServiceEvent : ServiceEvent

/**
 * A run of [CheckoutService.expireReservations] expired some checkouts.
 *
 * @property expired how many
 */
data class CheckoutsExpired(
    override val createdAt: Instant,
    val expired: Int
): CheckoutServiceEvent

/**
 * A run of [CheckoutService.recoverCompletions] settled checkouts left completing by a request
 * that stopped part way.
 *
 * @property completed how many had been paid for, so their sale was finished
 * @property abandoned how many hadn't, so they're active again
 */
data class CompletionsRecovered(
    override val createdAt: Instant,
    val completed: Int,
    val abandoned: Int
): CheckoutServiceEvent
