package io.dfox.commerce.domain.order

import io.dfox.commerce.domain.cart.CartId
import kotlin.time.Instant
import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.Money

/** A change to one order. An order's sequence numbers start at 0, with [OrderPlaced]. */
sealed interface OrderEvent : DomainEvent {
    val orderId: OrderId
    val sequenceNumber: Int
    val createdAt: Instant
}

@ConsistentCopyVisibility
data class OrderPlaced private constructor(
    override val orderId: OrderId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val cartId: CartId,
    val lines: List<OrderLine>
): OrderEvent {
    constructor(
        orderId: OrderId,
        createdAt: Instant,
        cartId: CartId,
        lines: List<OrderLine>
    ): this(
        orderId,
        sequenceNumber = 0,
        createdAt,
        cartId,
        lines
    )

    val total: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)
}
