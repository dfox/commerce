package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import kotlin.time.Instant

/** A change to one checkout. A checkout's sequence numbers start at 0, with [CheckoutStarted]. */
sealed interface CheckoutEvent : DomainEvent {
    val checkoutId: CheckoutId
    val sequenceNumber: Int
    val createdAt: Instant

    companion object {
        /**
         * What the other contexts hear of [event], or null if it's nothing they need. It's made
         * from the event alone, since it's published after the event is saved.
         */
        fun integrationEventFor(event: CheckoutEvent): SalesIntegrationEvent? =
            when (event) {
                is CheckoutCompleted -> CheckoutPaid(event.checkoutId, event.reservationId)
                is CheckoutStarted, is CheckoutCompletionBegan, is CheckoutCompletionAbandoned, is CheckoutEnded -> null
            }
    }
}

/**
 * A checkout of the cart at [cartVersion] started, with its stock held under [reservationId] and
 * its prices fixed in [lines], until [expiresAt]
 */
@ConsistentCopyVisibility
data class CheckoutStarted private constructor(
    override val checkoutId: CheckoutId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val cartId: CartId,
    val cartVersion: Int,
    val reservationId: ReservationId,
    val lines: List<CheckoutLine>,
    val expiresAt: Instant
): CheckoutEvent {
    constructor(
        checkoutId: CheckoutId,
        createdAt: Instant,
        cartId: CartId,
        cartVersion: Int,
        reservationId: ReservationId,
        lines: List<CheckoutLine>,
        expiresAt: Instant
    ): this(
        checkoutId,
        sequenceNumber = 0,
        createdAt,
        cartId,
        cartVersion,
        reservationId,
        lines,
        expiresAt
    )

    val total: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)
}

/** Paying for the checkout began, so it can't expire or be cancelled until that's over */
data class CheckoutCompletionBegan(
    override val checkoutId: CheckoutId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
): CheckoutEvent

/** The payment didn't go through, so the checkout is active again */
data class CheckoutCompletionAbandoned(
    override val checkoutId: CheckoutId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
): CheckoutEvent

/** The checkout's items were bought, so the stock held under [reservationId] is sold */
data class CheckoutCompleted(
    override val checkoutId: CheckoutId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reservationId: ReservationId
): CheckoutEvent

/** The checkout ended without a sale, for [reason] */
data class CheckoutEnded(
    override val checkoutId: CheckoutId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reason: EndReason
): CheckoutEvent
