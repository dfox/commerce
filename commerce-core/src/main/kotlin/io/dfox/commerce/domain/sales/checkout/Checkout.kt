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
 * A shopper buying a cart: the prices fixed when it started, and how far it has got. Its stock is
 * held by inventory under [reservationId], but inventory only follows what the checkout decides.
 * The checkout is the one place that says whether it can still be paid for, cancelled or expired.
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

    companion object {
        fun create(
            id: CheckoutId,
            cartId: CartId,
            cartVersion: Int,
            reservationId: ReservationId,
            lines: List<CheckoutLine>,
            expiresAt: Instant,
            at: Instant
        ) =
            CheckoutStarted(
                checkoutId = id,
                createdAt = at,
                cartId,
                cartVersion,
                reservationId,
                lines,
                expiresAt
            )

        fun applyStarted(event: CheckoutStarted) =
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
         * The checkout as [events] leave it, which is how a past version is loaded. Null if
         * there are no events.
         *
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
         * A checkout a store kept, from the properties of one it saved. Only stores may call this
         * (enforced by SourceRulesTest), since everything else changes a checkout through its events.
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
     * Whether it has been being paid for since before [at], which means the request paying for it
     * has stopped, if [at] is long enough ago that any request would have finished
     */
    fun isCompletingSince(at: Instant): Boolean =
        status == CheckoutStatus.Completing && completionBeganAt != null && completionBeganAt <= at

    /** Expiry is decided by the time, so a checkout is expired from [expiresAt], before anything records it */
    fun isExpiredAt(at: Instant): Boolean =
        status == CheckoutStatus.Active && at >= expiresAt

    /** The status as it stands at [at], which counts a checkout that's due to expire as expired */
    fun statusAt(at: Instant): CheckoutStatus =
        if (isExpiredAt(at)) CheckoutStatus.Ended(EndReason.EXPIRED) else status

    /** Starts paying, which stops the checkout expiring or being cancelled until it's over */
    fun beginCompletion(at: Instant): Result<CheckoutEvent, CheckoutError> =
        when (val current = statusAt(at)) {
            CheckoutStatus.Active -> Ok(CheckoutCompletionBegan(id, sequenceNumber = version + 1, createdAt = at))
            CheckoutStatus.Completing -> Err(CheckoutCompleting(id))
            CheckoutStatus.Completed, is CheckoutStatus.Ended -> Err(CheckoutClosed(current))
        }

    /**
     * Ends the checkout at the shopper's request. If it was already due to expire, it ends as
     * expired, since that's what happened first.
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

    /** Records that the checkout ran out of time, which it can only do from [expiresAt] */
    fun expire(at: Instant): Result<CheckoutEvent, CheckoutError> =
        when (status) {
            CheckoutStatus.Active ->
                if (isExpiredAt(at)) {
                    Ok(CheckoutEnded(id, sequenceNumber = version + 1, createdAt = at, EndReason.EXPIRED))
                }
                else {
                    Err(CheckoutNotExpired(id, expiresAt))
                }
            CheckoutStatus.Completing -> Err(CheckoutCompleting(id))
            CheckoutStatus.Completed, is CheckoutStatus.Ended -> Err(CheckoutClosed(status))
        }

    /** Ends a checkout that couldn't hold its cart, because the cart changed after it was read */
    fun endForCartChange(at: Instant): Result<CheckoutEvent, CheckoutError> =
        when (status) {
            CheckoutStatus.Active -> Ok(CheckoutEnded(id, sequenceNumber = version + 1, createdAt = at, EndReason.CART_CHANGED))
            CheckoutStatus.Completing -> Err(CheckoutCompleting(id))
            CheckoutStatus.Completed, is CheckoutStatus.Ended -> Err(CheckoutClosed(status))
        }

    /** The checkout as the request paying for it sees it, if one is */
    val completing: CompletingCheckout?
        get() = if (status == CheckoutStatus.Completing) Paying() else null

    /**
     * A checkout that's being paid for. Only the request that began paying holds one, and it alone
     * finishes it either way, so neither can fail.
     */
    sealed interface CompletingCheckout {
        /** The payment didn't go through, so the checkout is active again */
        fun abandon(at: Instant): CheckoutEvent

        /** The items were bought */
        fun complete(at: Instant): CheckoutEvent
    }

    private inner class Paying : CompletingCheckout {
        override fun abandon(at: Instant): CheckoutEvent =
            CheckoutCompletionAbandoned(id, sequenceNumber = version + 1, createdAt = at)

        override fun complete(at: Instant): CheckoutEvent =
            CheckoutCompleted(id, sequenceNumber = version + 1, createdAt = at, reservationId)
    }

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
