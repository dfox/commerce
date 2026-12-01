package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.cart.Cart.CartItem
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductChange

/**
 * An item in a cart, with its product as it is now.
 *
 * @property item the item
 * @property product the item's product as it is now
 * @property lineTotal the item's quantity at the product's current price
 * @property changes what's different about the product since the version the item records. While a
 * checkout holds the cart, a price change is measured to the price the checkout fixed, so a change
 * made after the checkout started isn't reported.
 */
data class CartItemView(
    val item: CartItem,
    val product: Product,
    val lineTotal: Money,
    val changes: List<ProductChange>
)
