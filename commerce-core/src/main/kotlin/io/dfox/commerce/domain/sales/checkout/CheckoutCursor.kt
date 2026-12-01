package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import kotlin.time.Instant

/**
 * A checkout's place in the order checkouts expire, soonest first, which a page of checkouts starts
 * after. Two can expire at the same moment, so the ID breaks the tie, which keeps every checkout's
 * place distinct.
 *
 * @property expiresAt when the checkout expires
 * @property checkoutId the checkout
 */
data class CheckoutCursor(val expiresAt: Instant, val checkoutId: CheckoutId) : Comparable<CheckoutCursor> {

    /**
     * Compares two places, so that the checkout that expires sooner comes first.
     *
     * @param other the other place
     * @return less than zero if this comes first, more than zero if [other] does, or zero for the
     * same place
     */
    override fun compareTo(other: CheckoutCursor): Int = SOONEST_FIRST.compare(this, other)

    /** Makes a cursor from a checkout */
    companion object {
        private val SOONEST_FIRST = compareBy<CheckoutCursor> { it.expiresAt }.thenBy { it.checkoutId.value }

        /**
         * Finds a checkout's place in the order.
         *
         * @param checkout the checkout
         * @return its place
         */
        fun of(checkout: Checkout): CheckoutCursor = CheckoutCursor(checkout.expiresAt, checkout.id)
    }
}
