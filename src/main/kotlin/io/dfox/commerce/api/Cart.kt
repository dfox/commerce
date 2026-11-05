package io.dfox.commerce.api

import io.dfox.commerce.domain.Product
import kotlin.uuid.Uuid
import io.dfox.commerce.api.CartItem as ApiCartItem
import io.dfox.commerce.domain.Cart as DomainCart

data class Cart(
    val id: Uuid,
    val items: List<ApiCartItem>
)

fun DomainCart.toApi(products: Map<Uuid, Product>): Cart {
    val apiItems = items.map { item ->
        val product = products[item.productId]
        ApiCartItem(
            item.productId,
            product?.sku.orEmpty(),
            product?.name.orEmpty(),
            product?.description.orEmpty(),
            item.quantity,
            item.updatedAt
        )
    }
    return Cart(id, apiItems)
}