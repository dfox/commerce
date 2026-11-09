package io.dfox.commerce.service.admin

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.product.Product

data class ProductSalesView(val product: Product, val unitsSold: Int, val revenue: Money)
