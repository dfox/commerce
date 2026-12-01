package io.dfox.commerce.service.reporting

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Page
import kotlinx.coroutines.flow.Flow

/**
 * Where [ProductSales] are kept up to date from order events. It can lag the orders saved, since
 * it only catches up when it hears of a new one.
 */
interface ProductSalesReport {
    /**
     * Finds a page of the products that have sold, best seller first. A product whose sales were
     * all refunded is still listed, with none sold.
     *
     * @param after the place to start after, or null to start with the best seller
     * @param size the most products the page holds
     * @return a page of products' sales, with where the next page starts
     */
    suspend fun findPage(after: ProductSalesCursor?, size: Int): Page<SoldProduct, ProductSalesCursor>

    /**
     * Finds the orders and revenue as they stand.
     *
     * @return the summary, which can be behind the latest orders
     */
    suspend fun findSummary(): SalesSummary

    /**
     * Throws the sales away and builds them again from everything sales has published.
     *
     * @return the summary of the sales once they're built again
     */
    suspend fun rebuild(): SalesSummary

    /**
     * Follows the revenue.
     *
     * @return the total [SalesSummary.revenue], and then each time it changes, including after a
     * rebuild
     */
    fun followRevenue(): Flow<Money>
}
