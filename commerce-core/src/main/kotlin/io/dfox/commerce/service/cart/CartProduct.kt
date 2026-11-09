package io.dfox.commerce.service.cart

import io.dfox.commerce.domain.product.Product
import io.dfox.commerce.domain.product.ProductChange

/**
 * A product in a cart, for showing it. [changes] are what's different since it was added. While a
 * checkout holds the cart, a price change is measured to the price the checkout fixed, so a change
 * made after the checkout started isn't reported.
 */
data class CartProduct(val product: Product, val changes: List<ProductChange>)
