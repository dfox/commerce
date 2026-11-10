package io.dfox.commerce.service.reporting

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.fold

/**
 * How much of each product has sold, less what was refunded, folded from what sales publishes. It's
 * a read model, so it can be thrown away and built again from sales' outbox at any time. [orders] and
 * [refunds] are those already counted, so an event seen twice, such as in a rebuild and then live,
 * is only counted once.
 */
@ConsistentCopyVisibility
data class ProductSales private constructor(
    val byProduct: Map<ProductId, ProductSalesLine>,
    val orders: Set<OrderId>,
    val refunds: Set<ReturnId>
) {
    companion object {
        val EMPTY = ProductSales(emptyMap(), emptySet(), emptySet())

        /** Folds [events] as they arrive, so only the sales are held, however many events there are */
        suspend fun replay(events: Flow<SalesIntegrationEvent>): ProductSales = events.fold(EMPTY, ProductSales::apply)
    }

    /** The money made from every product, less refunds, which is nothing before the first sale */
    val revenue: Money
        get() = byProduct.values.fold(Money.zero(Money.USD)) { total, line -> total + line.revenue }

    fun apply(event: SalesIntegrationEvent): ProductSales =
        when (event) {
            is SaleRecorded ->
                if (event.orderId in orders) {
                    this
                }
                else {
                    copy(
                        byProduct = event.lines.fold(byProduct) { sales, line ->
                            val sold = sales[line.productId]
                            sales + (
                                line.productId to ProductSalesLine(
                                    unitsSold = (sold?.unitsSold ?: 0) + line.quantity,
                                    revenue = sold?.revenue?.plus(line.lineTotal) ?: line.lineTotal
                                )
                            )
                        },
                        orders = orders + event.orderId
                    )
                }
            // Money only changes hands when a refund is made, so that's when a sale is taken off
            is RefundIssued ->
                if (event.returnId in refunds) {
                    this
                }
                else {
                    copy(
                        byProduct = event.lines.fold(byProduct) { sales, line ->
                            val sold = sales.getValue(line.productId)
                            sales + (
                                line.productId to ProductSalesLine(
                                    unitsSold = sold.unitsSold - line.quantity,
                                    revenue = sold.revenue - line.lineTotal
                                )
                            )
                        },
                        refunds = refunds + event.returnId
                    )
                }
            is CheckoutPaid, is ReturnAccepted, is RefundRequested -> this
        }
}
