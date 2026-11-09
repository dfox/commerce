package io.dfox.commerce.service.backoffice

/**
 * What each product has sold, best seller first, from the [orders] counted so far. Only products
 * that have sold are included.
 */
data class SalesView(val orders: Int, val products: List<ProductSalesView>)
