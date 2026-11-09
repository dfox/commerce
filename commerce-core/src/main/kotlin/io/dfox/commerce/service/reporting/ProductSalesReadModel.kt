package io.dfox.commerce.service.reporting

/**
 * Where [ProductSales] are kept up to date from order events. It can lag the orders saved, since
 * it only catches up when it hears of a new one.
 */
interface ProductSalesReadModel {
    /** The sales as they stand, which can be behind the latest orders */
    suspend fun findSales(): ProductSales

    /** Throws the sales away and builds them again from everything sales has published, and returns them */
    suspend fun rebuild(): ProductSales
}
