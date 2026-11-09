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

/** [lineTotal] is what the [quantity] cost, at the price the order paid */
data class SalesLine(val productId: ProductId, val quantity: Int, val lineTotal: Money)

/** An order was placed and paid for */
data class SaleRecorded(val orderId: OrderId, val lines: List<SalesLine>, val total: Money): SalesIntegrationEvent {
    override val key: String
        get() = orderId.toString()
}

/** A checkout was paid for, so the stock it held under [reservationId] is sold */
data class CheckoutPaid(val checkoutId: CheckoutId, val reservationId: ReservationId): SalesIntegrationEvent {
    override val key: String
        get() = checkoutId.toString()
}

/** A return was accepted, so its [lines] should come back into stock, under [restockId] */
data class ReturnAccepted(
    val orderId: OrderId,
    val returnId: ReturnId,
    val restockId: RestockId,
    val lines: List<SalesLine>
): SalesIntegrationEvent {
    override val key: String
        get() = orderId.toString()
}

/** A return's items are back in stock, so [amount] should go back through [captureId] */
data class RefundRequested(
    val orderId: OrderId,
    val returnId: ReturnId,
    val captureId: String,
    val amount: Money
): SalesIntegrationEvent {
    override val key: String
        get() = orderId.toString()
}

/** A return was refunded, so its [lines] are no longer sold */
data class RefundIssued(
    val orderId: OrderId,
    val returnId: ReturnId,
    val lines: List<SalesLine>,
    val amount: Money
): SalesIntegrationEvent {
    override val key: String
        get() = orderId.toString()
}
