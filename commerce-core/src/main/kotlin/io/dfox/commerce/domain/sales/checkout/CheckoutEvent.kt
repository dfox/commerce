package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import kotlin.time.Instant

/** Something that happened to a checkout */
sealed interface CheckoutEvent : DomainEvent {
    /** The checkout it happened to */
    val checkoutId: CheckoutId

    /** Where it comes in the checkout's events, starting at 0 for its start */
    val sequenceNumber: Int

    /** When it happened */
    val createdAt: Instant

    /** Says what other contexts hear of a checkout's events */
    companion object {
        /**
         * Finds what the other contexts hear of an event, which is published in the same
         * transaction that saves it. It's made from the event alone.
         *
         * @param event the event
         * @return the integration event, or null if it's nothing they need
         */
        fun integrationEventFor(event: CheckoutEvent): SalesIntegrationEvent? =
            when (event) {
                is CheckoutCompleted -> CheckoutPaid(event.checkoutId, event.reservationId)
                is CheckoutStarted, is CheckoutCompletionBegan, is CheckoutCompletionAbandoned, is CheckoutEnded -> null
            }
    }
}

/**
 * A checkout of a cart started, with its stock held and its prices fixed.
 *
 * @property cartId the cart
 * @property cartVersion the cart's version when it started
 * @property reservationId the reservation that holds its stock
 * @property lines what's being bought, at the prices fixed now
 * @property expiresAt when it runs out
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
    /**
     * Makes the event, which is always a checkout's first.
     *
     * @param checkoutId the new checkout's ID
     * @param createdAt when it started
     * @param cartId the cart
     * @param cartVersion the cart's version
     * @param reservationId the reservation that holds its stock
     * @param lines what's being bought
     * @param expiresAt when it runs out
     */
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

    /** What the shopper pays */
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

/**
 * The checkout's items were bought, so its held stock is sold. It's published to other contexts as
 * [CheckoutPaid].
 *
 * @property reservationId the reservation that holds its stock
 */
data class CheckoutCompleted(
    override val checkoutId: CheckoutId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reservationId: ReservationId
): CheckoutEvent

/**
 * The checkout ended without a sale.
 *
 * @property reason why
 */
data class CheckoutEnded(
    override val checkoutId: CheckoutId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reason: EndReason
): CheckoutEvent
