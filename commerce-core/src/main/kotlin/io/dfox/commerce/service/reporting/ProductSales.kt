package io.dfox.commerce.service.reporting

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent

/**
 * How much of each product in [byProduct] has sold, less what was refunded, with how many [orders]
 * there have been and the [revenue] from every product, folded from what sales publishes. It's a
 * read model, so it can be thrown away and built again from sales' log at any time.
 *
 * [byProduct] needn't hold every product, only those the events to come change, as
 * [productsChangedBy] says, so a store can keep each product's line apart and read only those an
 * event needs. It counts every event it's given, so giving each event once is up to whatever keeps
 * it, such as by remembering how far through the log it has got.
 */
@ConsistentCopyVisibility
data class ProductSales private constructor(
    val byProduct: Map<ProductId, ProductSalesLine>,
    val orders: Int,
    val revenue: Money
) {
    companion object {
        /** No sales, and no revenue, which is nothing before the first sale */
        val EMPTY = ProductSales(emptyMap(), 0, Money.zero(Money.USD))

        /** The sales of the products in [byProduct], after [orders] orders that made [revenue], such as part of what a store keeps */
        fun of(byProduct: Map<ProductId, ProductSalesLine>, orders: Int, revenue: Money): ProductSales {
            if (orders < 0) {
                throw IllegalArgumentException("Invalid number of orders: $orders")
            }
            return ProductSales(byProduct, orders, revenue)
        }

        /** The products that [event] changes the sales of, which are all that [apply] needs to hold */
        fun productsChangedBy(event: SalesIntegrationEvent): Set<ProductId> =
            when (event) {
                is SaleRecorded -> event.lines.map { it.productId }.toSet()
                is RefundIssued -> event.lines.map { it.productId }.toSet()
                is CheckoutPaid, is ReturnAccepted, is RefundRequested -> emptySet()
            }
    }

    // The revenue changes by each line's total, so it always agrees with the figures for each product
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
                    orders = orders + 1,
                    revenue = event.lines.fold(revenue) { total, line -> total + line.lineTotal }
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
                    },
                    revenue = event.lines.fold(revenue) { total, line -> total - line.lineTotal }
                )
            is CheckoutPaid, is ReturnAccepted, is RefundRequested -> this
        }
}
