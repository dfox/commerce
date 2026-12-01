package io.dfox.commerce.api

import io.dfox.commerce.service.sales.cart.ProductView
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * A product, as a shopper sees it.
 *
 * @property id the product's ID
 * @property sku the code the shop knows it by
 * @property name its name, in the language that the client asked for, if the product has it
 * @property description its description, in the same language as [name]
 * @property price what it costs
 * @property available how many can still be added to a cart
 * @property photos its photos, in their order, so the first is the one to show in a list
 */
data class Product(
    val id: Uuid,
    val sku: String,
    val name: String,
    val description: String,
    val price: Money,
    val available: Int,
    val photos: List<Photo>
)

/**
 * Maps a product for clients.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [Product], with its text in the first of [languages] it has
 */
fun ProductView.toApi(languages: List<Locale.LanguageRange>): Product {
    val text = product.translations.textFor(languages)
    return Product(
        id = product.id.value,
        sku = product.sku.value,
        name = text.name,
        description = text.description,
        price = product.price.toApi(),
        available,
        photos = product.photos.toApi(text.name)
    )
}
