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

/** Something that happened to an order */
sealed interface OrderEvent : DomainEvent {
    /** The order it happened to */
    val orderId: OrderId

    /** Where it comes in the order's events, starting at 0 for its placing */
    val sequenceNumber: Int

    /** When it happened */
    val createdAt: Instant

    /** Says what other contexts hear of an order's events */
    companion object {
        /**
         * Finds what the other contexts hear of an event, which is published in the same
         * transaction that saves it. It's made from the event alone. A return's restock is named
         * after the return, so inventory can't take the same return back twice.
         *
         * @param event the event
         * @return the integration event, or null if it's nothing they need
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

/**
 * An order was placed, for a checkout that was paid for.
 *
 * @property cartId the cart it was bought from
 * @property lines what was bought
 * @property captureId the payment that took the money, which a refund goes back through
 */
@ConsistentCopyVisibility
data class OrderPlaced private constructor(
    override val orderId: OrderId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val cartId: CartId,
    val lines: List<OrderLine>,
    val captureId: String
): OrderEvent {
    /**
     * Makes the event, which is always an order's first.
     *
     * @param orderId the new order's ID
     * @param createdAt when it was placed
     * @param cartId the cart it was bought from
     * @param lines what was bought
     * @param captureId the payment that took the money
     */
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

    /** What the shopper paid */
    val total: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)
}

/**
 * The order accepted a return.
 *
 * @property returnId the return
 * @property lines what's coming back, at the prices the order paid
 */
data class ReturnStarted(
    override val orderId: OrderId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val returnId: ReturnId,
    val lines: List<ReturnLine>
): OrderEvent {
    /** What the return is worth */
    val amount: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)
}

/**
 * A return's items are back in stock, so its money should go back to the card. It carries the
 * payment and the amount so that payments can be asked for the refund from this event alone.
 *
 * @property returnId the return
 * @property captureId the payment the order was taken with
 * @property amount how much to refund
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
 * A return's money went back to the card.
 *
 * @property returnId the return
 * @property refundId the payment processor's ID for the refund
 * @property lines what came back, repeated so that a projection of sales can take them off without
 * looking the return up
 */
data class ReturnRefunded(
    override val orderId: OrderId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val returnId: ReturnId,
    val refundId: String,
    val lines: List<ReturnLine>
): OrderEvent {
    /** How much was refunded */
    val amount: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)
}

/**
 * The payment processor refused a return's refund for good, so a person has to sort it out.
 *
 * @property returnId the return
 */
data class ReturnRefundFailed(
    override val orderId: OrderId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val returnId: ReturnId
): OrderEvent
