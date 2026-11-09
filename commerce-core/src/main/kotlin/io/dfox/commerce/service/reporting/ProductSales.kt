package io.dfox.commerce.service.reporting

import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.order.OrderId
import io.dfox.commerce.domain.sales.order.OrderPlaced
import io.dfox.commerce.domain.sales.order.ReturnId
import io.dfox.commerce.domain.sales.order.ReturnRefundFailed
import io.dfox.commerce.domain.sales.order.ReturnRefunded
import io.dfox.commerce.domain.sales.order.ReturnRestocked
import io.dfox.commerce.domain.sales.order.ReturnStarted
import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * How much of each product has sold, less what was refunded, folded from order events. It's a read
 * model, so it can be thrown away and built again from the events at any time. [orders] and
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

        fun replay(events: List<OrderEvent>): ProductSales = events.fold(EMPTY, ProductSales::apply)
    }

    fun apply(event: OrderEvent): ProductSales =
        when (event) {
            is OrderPlaced ->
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
            is ReturnRefunded ->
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
            is ReturnStarted, is ReturnRestocked, is ReturnRefundFailed -> this
        }
}
