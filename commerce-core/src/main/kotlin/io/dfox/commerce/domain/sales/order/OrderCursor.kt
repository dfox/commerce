package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.OrderId
import kotlin.time.Instant

/**
 * An order's place in the list of orders, newest first, which a page of orders starts after. Two
 * orders can be placed at the same moment, so the ID breaks the tie, which keeps every order's
 * place distinct.
 *
 * @property placedAt when the order was placed
 * @property orderId the order
 */
data class OrderCursor(val placedAt: Instant, val orderId: OrderId) : Comparable<OrderCursor> {

    /**
     * Compares two places, so that the newer order comes first.
     *
     * @param other the other place
     * @return less than zero if this comes first, more than zero if [other] does, or zero for the
     * same place
     */
    override fun compareTo(other: OrderCursor): Int = NEWEST_FIRST.compare(this, other)

    /** Makes a cursor from an order */
    companion object {
        private val NEWEST_FIRST = compareByDescending<OrderCursor> { it.placedAt }.thenByDescending { it.orderId.value }

        /**
         * Finds an order's place in the list.
         *
         * @param order the order
         * @return its place
         */
        fun of(order: Order): OrderCursor = OrderCursor(order.placedAt, order.id)
    }
}
