package io.dfox.commerce.api

import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.service.cart.CartProduct
import java.util.Locale
import kotlin.uuid.Uuid
import io.dfox.commerce.api.CartItem as ApiCartItem
import io.dfox.commerce.domain.cart.Cart as DomainCart
import io.dfox.commerce.domain.Money as DomainMoney

/** [total] is at current prices, and is null for an empty cart because it has no currency. */
data class Cart(
    val id: Uuid,
    val items: List<ApiCartItem>,
    val total: Money?
)

/** [products] holds every product in the cart */
fun DomainCart.toApi(products: Map<ProductId, CartProduct>, languages: List<Locale.LanguageRange>): Cart {
    val lineTotals = items.map { item -> products.getValue(item.productId).product.price * item.quantity }
    val apiItems = items.zip(lineTotals) { item, lineTotal ->
        val (product, changes) = products.getValue(item.productId)
        val text = product.translations.textFor(languages)
        ApiCartItem(
            item.productId.value,
            product.sku.value,
            text.name,
            text.description,
            item.quantity,
            product.price.toApi(),
            lineTotal.toApi(),
            item.updatedAt,
            changes.flatMap { it.toApi(languages) }
        )
    }
    return Cart(id.value, apiItems, lineTotals.reduceOrNull(DomainMoney::plus)?.toApi())
}
