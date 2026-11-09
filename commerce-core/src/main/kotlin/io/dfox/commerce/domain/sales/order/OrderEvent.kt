package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.cart.CartId
import kotlin.time.Instant
import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.Money

/** A change to one order. An order's sequence numbers start at 0, with [OrderPlaced]. */
sealed interface OrderEvent : DomainEvent {
    val orderId: OrderId
    val sequenceNumber: Int
    val createdAt: Instant
}

/** [captureId] is the payment that took the money, which a refund goes back through */
@ConsistentCopyVisibility
data class OrderPlaced private constructor(
    override val orderId: OrderId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val cartId: CartId,
    val lines: List<OrderLine>,
    val captureId: String
): OrderEvent {
    constructor(
        orderId: OrderId,
        createdAt: Instant,
        cartId: CartId,
        lines: List<OrderLine>,
        captureId: String
    ): this(
        orderId,
        sequenceNumber = 0,
        createdAt,
        cartId,
        lines,
        captureId
    )

    val total: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)
}

/** The order accepted a return of [lines], which is worth [amount] at the prices the order paid */
data class ReturnStarted(
    override val orderId: OrderId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val returnId: ReturnId,
    val lines: List<ReturnLine>
): OrderEvent {
    val amount: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)
}

/** The return's items are back in stock */
data class ReturnRestocked(
    override val orderId: OrderId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val returnId: ReturnId
): OrderEvent

/**
 * The return's money went back to the card. It repeats the [lines], so that a projection of
 * sales can take them off without looking the return up.
 */
data class ReturnRefunded(
    override val orderId: OrderId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val returnId: ReturnId,
    val refundId: String,
    val lines: List<ReturnLine>
): OrderEvent {
    val amount: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)
}

/** The processor refused the return's refund for good, so a person has to sort it out */
data class ReturnRefundFailed(
    override val orderId: OrderId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val returnId: ReturnId
): OrderEvent
