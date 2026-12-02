package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.time.Instant

/**
 * A shopper buying a cart. It's the one place that says whether the purchase can still be paid
 * for, cancelled or expired: it holds its cart, and its stock is held by inventory, but both only
 * follow what the checkout decides. `docs/design/checkout.md` explains how.
 *
 * @property id the checkout's ID
 * @property version the sequence number of its latest event
 * @property cartId the cart being bought
 * @property cartVersion the cart's version when the checkout started
 * @property reservationId the reservation that holds its stock
 * @property lines what's being bought, at the prices fixed when it started
 * @property expiresAt when it runs out, unless it's being paid for
 * @property status how far it has got, as recorded, which [statusAt] corrects for expiry
 * @property completionBeganAt when paying for it began, or null if it isn't being paid for
 */
@ConsistentCopyVisibility
data class Checkout private constructor(
    val id: CheckoutId,
    val version: Int,
    val cartId: CartId,
    val cartVersion: Int,
    val reservationId: ReservationId,
    val lines: List<CheckoutLine>,
    val expiresAt: Instant,
    val status: CheckoutStatus,
    val completionBeganAt: Instant? = null
) {
    init {
        if (lines.isEmpty()) {
            throw IllegalArgumentException("Checkout has no lines: $id")
        }
        if (lines.distinctBy { it.productId }.size != lines.size) {
            throw IllegalArgumentException("Checkout repeats a product: $id")
        }
    }

    /** Makes checkouts, from their events or from what a store kept */
    companion object {
        /**
         * Starts a checkout of a cart whose stock is already held.
         *
         * @param id the checkout's ID, which [CheckoutRepository.newId] chooses
         * @param cartId the cart
         * @param cartVersion the cart's version, which holding it checks against
         * @param reservationId the reservation that holds its stock
         * @param lines what's being bought, with the prices fixed now
         * @param expiresAt when it runs out
         * @param at when it started
         * @return the event that starts it, for the repository to save
         */
        fun create(
            id: CheckoutId,
            cartId: CartId,
            cartVersion: Int,
            reservationId: ReservationId,
            lines: List<CheckoutLine>,
            expiresAt: Instant,
            at: Instant
        ): CheckoutStarted =
            CheckoutStarted(
                checkoutId = id,
                createdAt = at,
                cartId,
                cartVersion,
                reservationId,
                lines,
                expiresAt
            )

        /**
         * Turns a checkout's start into the checkout.
         *
         * @param event the checkout's start
         * @return the checkout, active
         */
        fun applyStarted(event: CheckoutStarted): Checkout =
            Checkout(
                id = event.checkoutId,
                version = 0,
                event.cartId,
                event.cartVersion,
                event.reservationId,
                event.lines,
                event.expiresAt,
                status = CheckoutStatus.Active
            )

        /**
         * Rebuilds a checkout from its events, which is how a past version is loaded.
         *
         * @param events the checkout's events, from its start, in order
         * @return the checkout as [events] leave it, or null if there are none
         * @throws IllegalStateException if the events don't start with [CheckoutStarted] and follow on
         */
        fun replay(events: List<CheckoutEvent>): Checkout? {
            val first = events.firstOrNull() ?: return null
            if (first !is CheckoutStarted) {
                throw IllegalStateException("History doesn't start with CheckoutStarted: ${first.checkoutId}")
            }
            return events.drop(1).fold(applyStarted(first), Checkout::applyEvent)
        }

        /**
         * Rebuilds a checkout that a store kept, from the properties of the one it saved. Only
         * stores may call this (enforced by SourceRulesTest), since everything else changes a
         * checkout through its events.
         *
         * @param id the checkout's ID
         * @param version the sequence number of its latest event
         * @param cartId the cart being bought
         * @param cartVersion the cart's version when it started
         * @param reservationId the reservation that holds its stock
         * @param lines what's being bought
         * @param expiresAt when it runs out
         * @param status how far it has got
         * @param completionBeganAt when paying for it began, or null
         * @return the checkout
         * @throws IllegalArgumentException if what was kept isn't a valid checkout, which only
         * corrupted state could cause
         */
        fun restore(
            id: CheckoutId,
            version: Int,
            cartId: CartId,
            cartVersion: Int,
            reservationId: ReservationId,
            lines: List<CheckoutLine>,
            expiresAt: Instant,
            status: CheckoutStatus,
            completionBeganAt: Instant?
        ): Checkout {
            if (version < 0) {
                throw IllegalArgumentException("Invalid version: $version")
            }
            return Checkout(
                id,
                version,
                cartId,
                cartVersion,
                reservationId,
                lines,
                expiresAt,
                status,
                completionBeganAt
            )
        }
    }

    /** What the shopper pays */
    val total: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)

    /** Each product bought, once, since no line repeats one */
    val productIds: Set<ProductId>
        get() = lines.map { it.productId }.toSet()

    /**
     * Says whether it has been being paid for since before a time, which means the request paying
     * for it has stopped, if the time is long enough ago that any request would have finished.
     *
     * @param at the time
     * @return true if it's completing, and paying for it began on or before [at]
     */
    fun isCompletingSince(at: Instant): Boolean =
        status == CheckoutStatus.Completing && completionBeganAt != null && completionBeganAt <= at

    /**
     * Says whether it has run out. Expiry is decided by the time, so a checkout is expired from
     * [expiresAt], before anything records it.
     *
     * @param at the time to judge it by
     * @return true if it's active and [at] is on or after [expiresAt]
     */
    fun isExpiredAt(at: Instant): Boolean =
        status == CheckoutStatus.Active && at >= expiresAt

    /**
     * Finds how far it has got, counting a checkout that's due to expire as expired.
     *
     * @param at the time to judge it by
     * @return its status at [at]
     */
    fun statusAt(at: Instant): CheckoutStatus =
        if (isExpiredAt(at)) CheckoutStatus.Ended(EndReason.EXPIRED) else status

    /**
     * Starts paying, which stops the checkout expiring or being cancelled until it's over. Its
     * version check is what lets only one request pay for it.
     *
     * @param at when paying began
     * @return the [CheckoutEvent] saying what changed, or a [CheckoutError] saying why it can't
     */
    fun beginCompletion(at: Instant): Result<CheckoutEvent, CheckoutError> =
        when (val current = statusAt(at)) {
            CheckoutStatus.Active -> Ok(CheckoutCompletionBegan(id, sequenceNumber = version + 1, createdAt = at))
            CheckoutStatus.Completing -> Err(CheckoutCompleting(id))
            CheckoutStatus.Completed, is CheckoutStatus.Ended -> Err(CheckoutClosed(current))
        }

    /**
     * Ends the checkout at the shopper's request. If it was already due to expire, it ends as
     * expired, since that's what happened first.
     *
     * @param at when it was cancelled
     * @return the [CheckoutEvent] saying what changed, or a [CheckoutError] saying why it can't
     */
    fun cancel(at: Instant): Result<CheckoutEvent, CheckoutError> =
        when (status) {
            CheckoutStatus.Active -> {
                val reason = if (isExpiredAt(at)) EndReason.EXPIRED else EndReason.CANCELLED
                Ok(CheckoutEnded(id, sequenceNumber = version + 1, createdAt = at, reason))
            }
            CheckoutStatus.Completing -> Err(CheckoutCompleting(id))
            CheckoutStatus.Completed, is CheckoutStatus.Ended -> Err(CheckoutClosed(status))
        }

    /**
     * Records that the checkout ran out of time, which it can only do from [expiresAt].
     *
     * @param at the time it's recorded
     * @return the [CheckoutEvent] saying what changed, or a [CheckoutError] saying why it can't
     */
    fun expire(at: Instant): Result<CheckoutEvent, CheckoutError> =
        when (status) {
            CheckoutStatus.Active -> expiredAt(at)?.let(::Ok) ?: Err(CheckoutNotExpired(id, expiresAt))
            CheckoutStatus.Completing -> Err(CheckoutCompleting(id))
            CheckoutStatus.Completed, is CheckoutStatus.Ended -> Err(CheckoutClosed(status))
        }

    /**
     * Records that the checkout ran out of time, if it's due to. Unlike [expire], it can't be
     * refused, so a caller that has already found the checkout due needn't handle an error that
     * can't happen.
     *
     * @param at the time it's recorded
     * @return the [CheckoutEnded] that expires it, or null if it isn't due, as [isExpiredAt] says
     */
    fun expiredAt(at: Instant): CheckoutEnded? =
        if (isExpiredAt(at)) {
            CheckoutEnded(id, sequenceNumber = version + 1, createdAt = at, EndReason.EXPIRED)
        }
        else {
            null
        }

    /**
     * Ends a checkout that couldn't hold its cart, because the cart changed after it was read.
     *
     * @param at when it ended
     * @return the [CheckoutEvent] saying what changed, or a [CheckoutError] saying why it can't
     */
    fun endForCartChange(at: Instant): Result<CheckoutEvent, CheckoutError> =
        when (status) {
            CheckoutStatus.Active -> Ok(CheckoutEnded(id, sequenceNumber = version + 1, createdAt = at, EndReason.CART_CHANGED))
            CheckoutStatus.Completing -> Err(CheckoutCompleting(id))
            CheckoutStatus.Completed, is CheckoutStatus.Ended -> Err(CheckoutClosed(status))
        }

    /**
     * The checkout as the request paying for it sees it, as a [CompletingCheckout], or null if it
     * isn't being paid for
     */
    val completing: CompletingCheckout?
        get() = if (status == CheckoutStatus.Completing) Paying() else null

    /**
     * A checkout that's being paid for, as the request paying for it sees it. Only that request,
     * which began paying with [beginCompletion], holds one, from [completing], and it alone finishes
     * the payment either way, so neither [abandon] nor [complete] can fail.
     */
    sealed interface CompletingCheckout {
        /**
         * Makes the checkout active again, because the payment didn't go through.
         *
         * @param at when it was given up
         * @return [CheckoutCompletionAbandoned]
         */
        fun abandon(at: Instant): CheckoutEvent

        /**
         * Records that the items were bought.
         *
         * @param at when they were bought
         * @return [CheckoutCompleted]
         */
        fun complete(at: Instant): CheckoutEvent
    }

    private inner class Paying : CompletingCheckout {
        override fun abandon(at: Instant): CheckoutEvent =
            CheckoutCompletionAbandoned(id, sequenceNumber = version + 1, createdAt = at)

        override fun complete(at: Instant): CheckoutEvent =
            CheckoutCompleted(id, sequenceNumber = version + 1, createdAt = at, reservationId)
    }

    /**
     * Applies one of the checkout's events, which is how it changes, both live and when its events
     * are replayed.
     *
     * @param event the event, which must be the checkout's next
     * @return the checkout after the event
     * @throws IllegalStateException if the event is another checkout's, isn't the next, or moves it
     * from a status it can't leave that way
     */
    fun applyEvent(event: CheckoutEvent): Checkout {
        if (event.checkoutId != id) {
            throw IllegalStateException(
                "Event belongs to another checkout: " +
                "Checkout: $id, " +
                "Event checkout: ${event.checkoutId}"
            )
        }
        if (event.sequenceNumber != version + 1) {
            throw IllegalStateException(
                "Invalid sequence number: " +
                "Version: $version, " +
                "SequenceNumber: ${event.sequenceNumber}"
            )
        }
        return when (event) {
            is CheckoutStarted ->
                throw IllegalStateException("Cannot apply CheckoutStarted to existing checkout")
            is CheckoutCompletionBegan ->
                move(from = CheckoutStatus.Active, to = CheckoutStatus.Completing).copy(completionBeganAt = event.createdAt)
            is CheckoutCompletionAbandoned ->
                move(from = CheckoutStatus.Completing, to = CheckoutStatus.Active).copy(completionBeganAt = null)
            is CheckoutCompleted -> move(from = CheckoutStatus.Completing, to = CheckoutStatus.Completed)
            is CheckoutEnded -> move(from = CheckoutStatus.Active, to = CheckoutStatus.Ended(event.reason))
        }
    }

    private fun move(from: CheckoutStatus, to: CheckoutStatus): Checkout {
        if (status != from) {
            throw IllegalStateException("Checkout $id is $status, not $from")
        }
        return copy(version = version + 1, status = to)
    }
}
