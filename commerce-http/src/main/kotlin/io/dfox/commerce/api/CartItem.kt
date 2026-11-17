package io.dfox.commerce.api

import io.dfox.commerce.service.sales.cart.CartItemView
import java.util.Locale
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * [changes] are what's different about the product since it was added or last acknowledged, which
 * is empty if nothing is. [productVersion] is the product's current version, which the client
 * sends back to acknowledge the changes it showed. [photos] are the product's as it is now.
 */
data class CartItem (
    val productId: Uuid,
    val productVersion: Int,
    val sku: String,
    val name: String,
    val description: String,
    val quantity: Int,
    val unitPrice: Money,
    val lineTotal: Money,
    val updatedAt: Instant,
    val changes: List<ProductChange>,
    val photos: List<Photo>
)

fun CartItemView.toApi(languages: List<Locale.LanguageRange>): CartItem {
    val text = product.translations.textFor(languages)
    return CartItem(
        productId = product.id.value,
        productVersion = product.version,
        sku = product.sku.value,
        name = text.name,
        description = text.description,
        quantity = item.quantity,
        unitPrice = product.price.toApi(),
        lineTotal = lineTotal.toApi(),
        updatedAt = item.updatedAt,
        changes = changes.flatMap { it.toApi(languages) },
        photos = product.photos.toApi(text.name)
    )
}
