package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.cart.Cart

/**
 * A cart with what's needed to show it. [items] are in the order they were added. [total] is at
 * current prices, and is zero in USD for an empty cart, since prices are only ever in USD.
 */
data class CartView(val cart: Cart, val items: List<CartItemView>, val total: Money)
