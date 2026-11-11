package io.dfox.commerce.service.reporting

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.fold

/**
 * How much of each product has sold, less what was refunded, and how many [orders] there have been,
 * folded from what sales publishes. It's a read model, so it can be thrown away and built again
 * from sales' log at any time. It counts every event it's given, so giving each event once is up
 * to whatever keeps it, such as by remembering how far through the log it has got.
 */
@ConsistentCopyVisibility
data class ProductSales private constructor(
    val byProduct: Map<ProductId, ProductSalesLine>,
    val orders: Int
) {
    companion object {
        val EMPTY = ProductSales(emptyMap(), 0)

        /** The sales of the products in [byProduct], after [orders] orders, such as part of what a store keeps */
        fun of(byProduct: Map<ProductId, ProductSalesLine>, orders: Int): ProductSales {
            if (orders < 0) {
                throw IllegalArgumentException("Invalid number of orders: $orders")
            }
            return ProductSales(byProduct, orders)
        }

        /** The products that [event] changes the sales of, which are all that [apply] needs to hold */
        fun productsChangedBy(event: SalesIntegrationEvent): Set<ProductId> =
            when (event) {
                is SaleRecorded -> event.lines.map { it.productId }.toSet()
                is RefundIssued -> event.lines.map { it.productId }.toSet()
                is CheckoutPaid, is ReturnAccepted, is RefundRequested -> emptySet()
            }

        /** Folds [events] as they arrive, so only the sales are held, however many events there are */
        suspend fun replay(events: Flow<SalesIntegrationEvent>): ProductSales = events.fold(EMPTY, ProductSales::apply)
    }

    /** The money made from every product, less refunds, which is nothing before the first sale */
    val revenue: Money
        get() = byProduct.values.fold(Money.zero(Money.USD)) { total, line -> total + line.revenue }

    /** These sales and [other]'s together, such as two partitions' of sales' log */
    operator fun plus(other: ProductSales): ProductSales =
        ProductSales(
            byProduct = (byProduct.keys + other.byProduct.keys).associateWith { productId ->
                listOfNotNull(byProduct[productId], other.byProduct[productId])
                    .reduce { total, line -> ProductSalesLine(total.unitsSold + line.unitsSold, total.revenue + line.revenue) }
            },
            orders = orders + other.orders
        )

    fun apply(event: SalesIntegrationEvent): ProductSales =
        when (event) {
            is SaleRecorded ->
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
                    orders = orders + 1
                )
            // Money only changes hands when a refund is made, so that's when a sale is taken off
            is RefundIssued ->
                copy(
                    byProduct = event.lines.fold(byProduct) { sales, line ->
                        val sold = sales[line.productId]
                            ?: throw IllegalStateException("${line.productId} was refunded before it sold")
                        sales + (
                            line.productId to ProductSalesLine(
                                unitsSold = sold.unitsSold - line.quantity,
                                revenue = sold.revenue - line.lineTotal
                            )
                        )
                    }
                )
            is CheckoutPaid, is ReturnAccepted, is RefundRequested -> this
        }
}
