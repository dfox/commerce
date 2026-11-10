package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import kotlin.time.Instant

/**
 * A checkout's place in the order checkouts expire, soonest first. Two can expire at the same
 * moment, so the ID breaks the tie, which keeps every checkout's place distinct.
 */
data class CheckoutCursor(val expiresAt: Instant, val checkoutId: CheckoutId) : Comparable<CheckoutCursor> {

    override fun compareTo(other: CheckoutCursor): Int = SOONEST_FIRST.compare(this, other)

    companion object {
        private val SOONEST_FIRST = compareBy<CheckoutCursor> { it.expiresAt }.thenBy { it.checkoutId.value }

        fun of(checkout: Checkout): CheckoutCursor = CheckoutCursor(checkout.expiresAt, checkout.id)
    }
}
