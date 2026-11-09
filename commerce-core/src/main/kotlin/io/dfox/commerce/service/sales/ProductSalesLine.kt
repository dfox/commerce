package io.dfox.commerce.service.sales

import io.dfox.commerce.domain.Money

/** [unitsSold] and [revenue] are less any refunds. Revenue is at the prices each order paid. */
data class ProductSalesLine(val unitsSold: Int, val revenue: Money)
