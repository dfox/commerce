package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.catalog.product.Product

/** A product as the shop shows it, with how many can still be added to a cart */
data class ProductView(val product: Product, val available: Int)
