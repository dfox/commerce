package io.dfox.commerce.api

import io.dfox.commerce.service.sales.cart.FamilyDetailsView
import io.dfox.commerce.service.sales.cart.ProductDetailsView
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * A product as its own page shows it: its text, price, availability and photos, its [attributes],
 * each named in the language that the client asked for, and its [family], or null if it's in none
 */
data class ProductDetails(
    val id: Uuid,
    val sku: String,
    val name: String,
    val description: String,
    val price: Money,
    val available: Int,
    val photos: List<Photo>,
    val attributes: List<ProductAttribute>,
    val family: FamilyDetails?
)

/**
 * A family as one of its products' pages shows it, so that another of them can be chosen. Its
 * [options] are the attributes its [products] differ by, in the order they're chosen.
 */
data class FamilyDetails(
    val id: Uuid,
    val name: String,
    val description: String,
    val options: List<FamilyOption>,
    val products: List<FamilyProduct>
)

/** An attribute a family's products differ by, with each of the [values] they have for it */
data class FamilyOption(val attributeId: Uuid, val name: String, val values: List<String>)

/** One of a family's products, with its value for each of the family's options, by the attribute's ID */
data class FamilyProduct(val id: Uuid, val values: Map<Uuid, String>, val available: Int)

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
        attributes = product.attributes.toApi(attributes, languages),
        family = family?.toApi(languages)
    )
}

private fun FamilyDetailsView.toApi(languages: List<Locale.LanguageRange>): FamilyDetails {
    val text = listing.family.translations.textFor(languages)
    return FamilyDetails(
        id = listing.family.id.value,
        name = text.name,
        description = text.description,
        options = listing.options.map { option ->
            FamilyOption(
                option.attribute.id.value,
                option.attribute.names.nameFor(languages),
                option.values.map { it.value }
            )
        },
        products = listing.products.map { product ->
            FamilyProduct(
                product.id.value,
                // The listing's products are all ones the family lists
                listing.family.valuesOf(product.id)?.toApi().orEmpty(),
                available.getValue(product.id)
            )
        }
    )
}
