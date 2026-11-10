package io.dfox.commerce.api

import io.dfox.commerce.service.sales.cart.CartView
import java.util.Locale
import kotlin.uuid.Uuid
import io.dfox.commerce.api.CartItem as ApiCartItem

/** [total] is at current prices, and is zero for an empty cart */
data class Cart(
    val id: Uuid,
    val items: List<ApiCartItem>,
    val total: Money
)

fun CartView.toApi(languages: List<Locale.LanguageRange>): Cart =
    Cart(cart.id.value, items.map { it.toApi(languages) }, total.toApi())
