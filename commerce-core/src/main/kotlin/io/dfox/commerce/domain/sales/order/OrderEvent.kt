package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.cart.CartId
import kotlin.time.Instant
import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.domain.sales.published.SalesLine

/** A change to one order. An order's sequence numbers start at 0, with [OrderPlaced]. */
sealed interface OrderEvent : DomainEvent {
    val orderId: OrderId
    val sequenceNumber: Int
    val createdAt: Instant

    companion object {
        /**
         * What the other contexts hear of [event], or null if it's nothing they need. It's made
         * from the event alone, since it's published after the event is saved, when the order may
         * have moved on. A return's restock is named after the return, so inventory can't take the
         * same return back twice.
         */
        fun integrationEventFor(event: OrderEvent): SalesIntegrationEvent? =
            when (event) {
                is OrderPlaced ->
                    SaleRecorded(
                        orderId = event.orderId,
                        lines = event.lines.map { line -> SalesLine(line.productId, line.quantity, line.lineTotal) },
                        event.total
                    )
                is ReturnStarted ->
                    ReturnAccepted(
                        orderId = event.orderId,
                        event.returnId,
                        restockId = RestockId(event.returnId.value),
                        lines = event.lines.toSalesLines()
                    )
                is ReturnRestocked ->
                    RefundRequested(
                        orderId = event.orderId,
                        returnId = event.returnId,
                        captureId = event.captureId,
                        amount = event.amount
                    )
                is ReturnRefunded ->
                    RefundIssued(
                        orderId = event.orderId,
                        event.returnId,
                        lines = event.lines.toSalesLines(),
                        event.amount
                    )
                is ReturnRefundFailed -> null
            }

        private fun List<ReturnLine>.toSalesLines(): List<SalesLine> =
            map { line -> SalesLine(line.productId, line.quantity, line.lineTotal) }
    }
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

/**
 * The return's items are back in stock, so [amount] should go back through [captureId], the
 * payment the order was taken with. It carries both so that payments can be asked for the refund
 * from this event alone.
 */
data class ReturnRestocked(
    override val orderId: OrderId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val returnId: ReturnId,
    val captureId: String,
    val amount: Money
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
