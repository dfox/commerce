package io.dfox.commerce.domain.sales.published

import io.dfox.commerce.domain.IntegrationEvent
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId

/**
 * What sales tells the other contexts. Each comes from an order or a checkout, as it's saved, and
 * is keyed by it, so that one order's events stay in order.
 */
sealed interface SalesIntegrationEvent : IntegrationEvent

/**
 * Some of one product that was sold, or returned.
 *
 * @property productId the product
 * @property quantity how many
 * @property lineTotal what they cost, at the price the order paid
 */
data class SalesLine(val productId: ProductId, val quantity: Int, val lineTotal: Money)

/**
 * An order was placed and paid for.
 *
 * @property orderId the order
 * @property lines what was sold
 * @property total what the order cost
 */
data class SaleRecorded(val orderId: OrderId, val lines: List<SalesLine>, val total: Money): SalesIntegrationEvent {
    override val key: String
        get() = orderId.toString()
}

/**
 * A checkout was paid for, so the stock it held is sold.
 *
 * @property checkoutId the checkout
 * @property reservationId the reservation that holds its stock
 */
data class CheckoutPaid(val checkoutId: CheckoutId, val reservationId: ReservationId): SalesIntegrationEvent {
    override val key: String
        get() = checkoutId.toString()
}

/**
 * A return was accepted, so its items should come back into stock.
 *
 * @property orderId the order the items came from
 * @property returnId the return
 * @property restockId the name to take the stock back under, so it's only taken back once
 * @property lines what's being returned
 */
data class ReturnAccepted(
    val orderId: OrderId,
    val returnId: ReturnId,
    val restockId: RestockId,
    val lines: List<SalesLine>
): SalesIntegrationEvent {
    override val key: String
        get() = orderId.toString()
}

/**
 * A return's items are back in stock, so the shopper should get their money back.
 *
 * @property orderId the order
 * @property returnId the return, which is the refund's reference
 * @property captureId the payment the money was taken by, which it goes back through
 * @property amount how much to refund
 */
data class RefundRequested(
    val orderId: OrderId,
    val returnId: ReturnId,
    val captureId: String,
    val amount: Money
): SalesIntegrationEvent {
    override val key: String
        get() = orderId.toString()
}

/**
 * A return was refunded, so its items are no longer sold.
 *
 * @property orderId the order
 * @property returnId the return
 * @property lines what was returned
 * @property amount how much was refunded
 */
data class RefundIssued(
    val orderId: OrderId,
    val returnId: ReturnId,
    val lines: List<SalesLine>,
    val amount: Money
): SalesIntegrationEvent {
    override val key: String
        get() = orderId.toString()
}
