package io.dfox.commerce.service.sales

import io.dfox.commerce.domain.Money

/** [revenue] is what the product's units sold for, at the prices each order paid */
data class ProductSalesLine(val unitsSold: Int, val revenue: Money)
