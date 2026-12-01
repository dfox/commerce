package io.dfox.commerce.infrastructure.messaging.kafka.reporting

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Page
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.product.ProductSalesTopology
import io.dfox.commerce.service.reporting.ProductSalesCursor
import io.dfox.commerce.service.reporting.SalesSummary
import io.dfox.commerce.service.reporting.SoldProduct
import org.apache.kafka.streams.state.ReadOnlyKeyValueStore

/** Reads the sales report that [ProductSalesTopology] writes, from a copy of it, keyed as [ReportKeys] says */
internal object ReportReads {
    /**
     * Reads a page of the best sellers, the most sold first.
     *
     * @param report a copy of the report
     * @param after where the last page ended, or null to start with the best
     * @param size the most products on the page
     * @return the page
     */
    fun findPage(report: ReadOnlyKeyValueStore<String, ByteArray>, after: ProductSalesCursor?, size: Int): Page<SoldProduct, ProductSalesCursor> {
        // Just past the cursor's place, since a range includes both ends
        val from = after?.let { ReportKeys.rankOf(it.productId, it.unitsSold) + "\u0000" } ?: ReportKeys.FIRST_RANK
        val products = report.range(from, ReportKeys.LAST_RANK).use { ranks ->
            ranks.asSequence().take(size + 1).map { rank -> ReportKeys.productOf(rank.key) }.toList()
        }
        val sold = products.asSequence().mapNotNull { productId ->
            report.get(ReportKeys.lineOf(productId))?.let(ProductSalesTopology::lineOf)?.let { line ->
                SoldProduct(productId, line.unitsSold, line.revenue)
            }
        }
        return Page.of(sold, size, ProductSalesCursor::of)
    }

    /**
     * Reads the orders and revenue.
     *
     * @param report a copy of the report
     * @return the summary, which is none before anything is counted
     */
    fun summaryOf(report: ReadOnlyKeyValueStore<String, ByteArray>): SalesSummary =
        SalesSummary(
            orders = report.get(ReportKeys.ORDERS)?.let { String(it).toInt() } ?: 0,
            revenue = report.get(ReportKeys.REVENUE)?.let(ProductSalesTopology::moneyOf) ?: Money.zero(Money.USD)
        )
}
