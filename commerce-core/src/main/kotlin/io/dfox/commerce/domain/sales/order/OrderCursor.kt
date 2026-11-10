package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.OrderId
import kotlin.time.Instant

/**
 * An order's place in the list of orders, newest first. Two orders can be placed at the same
 * moment, so the ID breaks the tie, which keeps every order's place distinct.
 */
data class OrderCursor(val placedAt: Instant, val orderId: OrderId) : Comparable<OrderCursor> {

    override fun compareTo(other: OrderCursor): Int = NEWEST_FIRST.compare(this, other)

    companion object {
        private val NEWEST_FIRST = compareByDescending<OrderCursor> { it.placedAt }.thenByDescending { it.orderId.value }

        fun of(order: Order): OrderCursor = OrderCursor(order.placedAt, order.id)
    }
}
