package io.dfox.commerce.service.reporting

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * What a product has sold, less refunds, as [ProductSalesLine] counts it.
 *
 * @property productId the product
 * @property unitsSold how many it has sold
 * @property revenue the money it has taken
 */
data class SoldProduct(val productId: ProductId, val unitsSold: Int, val revenue: Money)
