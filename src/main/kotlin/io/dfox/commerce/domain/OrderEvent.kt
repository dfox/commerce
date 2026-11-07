package io.dfox.commerce.domain

import kotlin.time.Instant
import kotlin.uuid.Uuid

/** A change to one order. An order's sequence numbers start at 0, with [OrderPlaced]. */
sealed interface OrderEvent : Event {
    val orderId: Uuid
    val sequenceNumber: Int
    val createdAt: Instant
}

@ConsistentCopyVisibility
data class OrderPlaced private constructor(
    override val orderId: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val cartId: Uuid,
    val lines: List<OrderLine>
): OrderEvent {
    constructor(
        orderId: Uuid,
        createdAt: Instant,
        cartId: Uuid,
        lines: List<OrderLine>
    ): this(orderId, 0, createdAt, cartId, lines)

    val total: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)
}

sealed interface OrderRepositoryError

data class OrderAlreadyExists(val orderId: Uuid): OrderRepositoryError
