package io.dfox.commerce.api

import io.dfox.commerce.service.sales.cart.CartItemView
import java.util.Locale
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * One product in a shopper's cart.
 *
 * @property productId the product
 * @property productVersion the product's current version, which the client sends back to acknowledge
 * the changes it showed
 * @property sku the code the shop knows it by
 * @property name its name, in the language the client asked for
 * @property description its description, in the language the client asked for
 * @property quantity how many
 * @property unitPrice what one costs now
 * @property lineTotal what they all cost now
 * @property updatedAt when the item last changed
 * @property changes what's different about the product since it was added or last acknowledged, which
 * is empty if nothing is
 * @property photos the product's photos, as it is now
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

/**
 * Maps one of a cart's items for clients.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [CartItem], with the product's text, and its changes, in the first of [languages] it has
 */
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
