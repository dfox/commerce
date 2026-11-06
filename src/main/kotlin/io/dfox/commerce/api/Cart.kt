package io.dfox.commerce.api

import io.dfox.commerce.domain.Product
import kotlin.uuid.Uuid
import io.dfox.commerce.api.CartItem as ApiCartItem
import io.dfox.commerce.domain.Cart as DomainCart
import io.dfox.commerce.domain.Money as DomainMoney

/** [total] is at current prices, and is null for an empty cart because it has no currency. */
data class Cart(
    val id: Uuid,
    val items: List<ApiCartItem>,
    val total: Money?
)

fun DomainCart.toApi(products: Map<Uuid, Product>): Cart {
    val lineTotals = items.map { item -> products.getValue(item.productId).price * item.quantity }
    val apiItems = items.zip(lineTotals) { item, lineTotal ->
        val product = products.getValue(item.productId)
        ApiCartItem(
            item.productId,
            product.sku,
            product.name,
            product.description,
            item.quantity,
            product.price.toApi(),
            lineTotal.toApi(),
            item.updatedAt
        )
    }
    return Cart(id, apiItems, lineTotals.reduceOrNull(DomainMoney::plus)?.toApi())
}
