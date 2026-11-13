package io.dfox.commerce.service.reporting

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId

/** What the product has sold, less refunds, as [ProductSalesLine] counts it */
data class SoldProduct(val productId: ProductId, val unitsSold: Int, val revenue: Money)
