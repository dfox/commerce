package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.cart.Cart.CartItem
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductChange

/**
 * An item with its product as it is now. [lineTotal] is at the product's current price. [changes]
 * are what's different since the item's product version. While a checkout holds the cart, a price
 * change is measured to the price the checkout fixed, so a change made after the checkout started
 * isn't reported.
 */
data class CartItemView(
    val item: CartItem,
    val product: Product,
    val lineTotal: Money,
    val changes: List<ProductChange>
)
