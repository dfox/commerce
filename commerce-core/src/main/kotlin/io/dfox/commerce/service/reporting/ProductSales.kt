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
 * How much of each product has sold, less what was refunded, folded from what sales publishes. It's
 * a read model, so it can be thrown away and built again from sales' log at any time. It counts
 * every event it's given, so giving each event once is up to whatever keeps it, such as by
 * remembering how far through the log it has got.
 *
 * @property byProduct each product's sales. It needn't hold every product, only those the events to
 * come change, as [productsChangedBy] says, so a store can keep each product's line apart and read
 * only those an event needs.
 * @property orders how many orders there have been
 * @property revenue the money taken from every product, less refunds
 */
@ConsistentCopyVisibility
data class ProductSales private constructor(
    val byProduct: Map<ProductId, ProductSalesLine>,
    val orders: Int,
    val revenue: Money
) {
    /** Makes sales, empty or from what a store kept */
    companion object {
        /** No sales, and no revenue, which is how things stand before the first sale */
        val EMPTY = ProductSales(emptyMap(), 0, Money.zero(Money.USD))

        /**
         * Makes sales from counts already made, such as part of what a store keeps.
         *
         * @param byProduct the sales of some products
         * @param orders how many orders there have been
         * @param revenue the money taken, less refunds
         * @return the sales
         * @throws IllegalArgumentException if [orders] is negative, which only corrupted state
         * could cause
         */
        fun of(byProduct: Map<ProductId, ProductSalesLine>, orders: Int, revenue: Money): ProductSales {
            if (orders < 0) {
                throw IllegalArgumentException("Invalid number of orders: $orders")
            }
            return ProductSales(byProduct, orders, revenue)
        }

        /**
         * Finds the products an event changes the sales of, which are all that [apply] needs to
         * hold.
         *
         * @param event the event
         * @return the products, or an empty set if it changes no sales
         */
        fun productsChangedBy(event: SalesIntegrationEvent): Set<ProductId> =
            when (event) {
                is SaleRecorded -> event.lines.map { it.productId }.toSet()
                is RefundIssued -> event.lines.map { it.productId }.toSet()
                is CheckoutPaid, is ReturnAccepted, is RefundRequested -> emptySet()
            }
    }

    /**
     * Counts one of sales' events. A sale adds to each product and to the orders, and a refund
     * takes off what it gave back. Other events change nothing.
     *
     * @param event the event
     * @return the sales after counting it
     * @throws IllegalStateException if a refund names a product that never sold, which only a bug
     * could cause
     */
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
