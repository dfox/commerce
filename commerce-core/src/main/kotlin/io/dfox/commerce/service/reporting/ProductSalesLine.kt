package io.dfox.commerce.service.reporting

import io.dfox.commerce.domain.Money

/**
 * One product's sales.
 *
 * @property unitsSold how many it has sold, less those refunded
 * @property revenue the money it has taken, at the prices each order paid, less refunds
 */
data class ProductSalesLine(val unitsSold: Int, val revenue: Money)
