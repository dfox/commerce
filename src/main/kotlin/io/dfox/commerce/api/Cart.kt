package io.dfox.commerce.api

import kotlin.uuid.Uuid
import io.dfox.commerce.api.CartItem as ApiCartItem
import io.dfox.commerce.domain.Cart as DomainCart

data class Cart(
    val id: Uuid,
    val items: List<ApiCartItem>
)

fun DomainCart.toApi(): Cart {
    val apiItems = items.map { item ->
        ApiCartItem(item.productId, item.quantity, item.updatedAt)
    }
    return Cart(id, apiItems)
}