package io.dfox.commerce.service.sales

import io.dfox.commerce.domain.order.OrderEvent
import io.dfox.commerce.domain.order.OrderId
import io.dfox.commerce.domain.order.OrderPlaced
import io.dfox.commerce.domain.product.ProductId

/**
 * How much of each product has sold, folded from order events. It's a read model, so it can be
 * thrown away and built again from the events at any time. [orders] are those already counted,
 * so an event seen twice, such as in a rebuild and then live, is only counted once.
 */
@ConsistentCopyVisibility
data class ProductSales private constructor(
    val byProduct: Map<ProductId, ProductSalesLine>,
    val orders: Set<OrderId>
) {
    companion object {
        val EMPTY = ProductSales(emptyMap(), emptySet())

        fun replay(events: List<OrderEvent>): ProductSales = events.fold(EMPTY, ProductSales::apply)
    }

    fun apply(event: OrderEvent): ProductSales =
        when (event) {
            is OrderPlaced ->
                if (event.orderId in orders) {
                    this
                }
                else {
                    ProductSales(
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
        }
}
