package io.dfox.commerce.domain.sales.cart

import kotlin.time.Instant

/**
 * A cart's place in the order carts were last changed, longest ago first. Two can change at the
 * same moment, so the ID breaks the tie, which keeps every cart's place distinct.
 */
data class CartCursor(val updatedAt: Instant, val cartId: CartId) : Comparable<CartCursor> {

    override fun compareTo(other: CartCursor): Int = LONGEST_AGO_FIRST.compare(this, other)

    companion object {
        private val LONGEST_AGO_FIRST = compareBy<CartCursor> { it.updatedAt }.thenBy { it.cartId.value }

        fun of(cart: Cart): CartCursor = CartCursor(cart.updatedAt, cart.id)
    }
}
