package io.dfox.commerce.api

import io.dfox.commerce.service.sales.cart.CartView
import java.util.Locale
import kotlin.uuid.Uuid
import io.dfox.commerce.api.CartItem as ApiCartItem

/**
 * A shopper's cart.
 *
 * @property id the cart's ID
 * @property items what it holds
 * @property total what its items cost, at current prices, which is zero for an empty cart
 */
data class Cart(
    val id: Uuid,
    val items: List<ApiCartItem>,
    val total: Money
)

/**
 * Maps a cart for clients.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [Cart], with each product's text in the first of [languages] it has
 */
fun CartView.toApi(languages: List<Locale.LanguageRange>): Cart =
    Cart(cart.id.value, items.map { it.toApi(languages) }, total.toApi())
