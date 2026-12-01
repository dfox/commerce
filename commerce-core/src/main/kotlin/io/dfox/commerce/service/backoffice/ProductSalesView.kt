package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.product.Product

/**
 * A product's sales, as the admin page shows them.
 *
 * @property product the product
 * @property unitsSold how many it has sold, less refunds
 * @property revenue the money it has taken, less refunds
 */
data class ProductSalesView(val product: Product, val unitsSold: Int, val revenue: Money)
