package io.dfox.commerce.domain.sales.cart

import kotlin.time.Instant

/**
 * A cart's place in the order carts were last changed, longest ago first, which a page of carts
 * starts after. Two can change at the same moment, so the ID breaks the tie, which keeps every
 * cart's place distinct.
 *
 * @property updatedAt when the cart last changed
 * @property cartId the cart
 */
data class CartCursor(val updatedAt: Instant, val cartId: CartId) : Comparable<CartCursor> {

    /**
     * Compares two places, so that the cart changed longer ago comes first.
     *
     * @param other the other place
     * @return less than zero if this comes first, more than zero if [other] does, or zero for the
     * same place
     */
    override fun compareTo(other: CartCursor): Int = LONGEST_AGO_FIRST.compare(this, other)

    /** Makes a cursor from a cart */
    companion object {
        private val LONGEST_AGO_FIRST = compareBy<CartCursor> { it.updatedAt }.thenBy { it.cartId.value }

        /**
         * Finds a cart's place in the order.
         *
         * @param cart the cart
         * @return the place of [cart], as it is now
         */
        fun of(cart: Cart): CartCursor = CartCursor(cart.updatedAt, cart.id)
    }
}
