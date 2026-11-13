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
     * Up to [size] of the products that have sold, best seller first, after [after] or from the
     * best. A product whose sales were all refunded is still listed, with none sold.
     */
    suspend fun findPage(after: ProductSalesCursor?, size: Int): Page<SoldProduct, ProductSalesCursor>

    /** The orders and revenue as they stand, which can be behind the latest orders */
    suspend fun findSummary(): SalesSummary

    /** Throws the sales away and builds them again from everything sales has published, and returns them */
    suspend fun rebuild(): SalesSummary

    /** The total [SalesSummary.revenue], and then each time it changes, including after a rebuild */
    fun followRevenue(): Flow<Money>
}
