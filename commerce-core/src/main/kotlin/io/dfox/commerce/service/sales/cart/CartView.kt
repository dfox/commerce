package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.cart.Cart

/**
 * A cart with what's needed to show it. [items] are in the order they were added. [total] is at
 * current prices, and is null for an empty cart because it has no currency.
 */
data class CartView(val cart: Cart, val items: List<CartItemView>, val total: Money?)
