package io.dfox.commerce.api

import io.dfox.commerce.service.sales.cart.ProductDetailsView
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * A product as its own page shows it: what the list gives for it, and its [attributes], each
 * named in the language that the client asked for
 */
data class ProductDetails(
    val id: Uuid,
    val sku: String,
    val name: String,
    val description: String,
    val price: Money,
    val available: Int,
    val photos: List<Photo>,
    val attributes: List<ProductAttribute>
)

fun ProductDetailsView.toApi(languages: List<Locale.LanguageRange>): ProductDetails {
    val text = product.translations.textFor(languages)
    return ProductDetails(
        id = product.id.value,
        sku = product.sku.value,
        name = text.name,
        description = text.description,
        price = product.price.toApi(),
        available,
        photos = product.photos.toApi(text.name),
        attributes = product.attributes.toApi(attributes, languages)
    )
}
