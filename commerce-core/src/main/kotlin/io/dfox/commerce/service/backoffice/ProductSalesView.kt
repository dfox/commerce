package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.product.Product

data class ProductSalesView(val product: Product, val unitsSold: Int, val revenue: Money)
