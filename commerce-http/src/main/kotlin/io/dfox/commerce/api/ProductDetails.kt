package io.dfox.commerce.api

import io.dfox.commerce.service.sales.cart.FamilyDetailsView
import io.dfox.commerce.service.sales.cart.ProductDetailsView
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * A product as its own page shows it.
 *
 * @property id the product's ID
 * @property sku the code the shop knows it by
 * @property name its name, in the language the client asked for
 * @property description its description, in the language the client asked for
 * @property price what it costs
 * @property available how many can still be added to a cart
 * @property photos its photos, in the order they show
 * @property attributes its attributes' values, each named in the language the client asked for
 * @property family its family, or null if it's in none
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
 * A family as one of its products' pages shows it, so that another of them can be chosen.
 *
 * @property id the family's ID
 * @property name its name, in the language the client asked for
 * @property description its description, in the language the client asked for
 * @property options the attributes its [products] differ by, in the order they're chosen
 * @property products its products
 */
data class FamilyDetails(
    val id: Uuid,
    val name: String,
    val description: String,
    val options: List<FamilyOption>,
    val products: List<FamilyProduct>
)

/**
 * An attribute a family's products differ by.
 *
 * @property attributeId the attribute
 * @property name its name, in the language the client asked for
 * @property values each of the values the products have for it
 */
data class FamilyOption(val attributeId: Uuid, val name: String, val values: List<String>)

/**
 * One of a family's products.
 *
 * @property id the product's ID
 * @property values its value for each of the family's options, by the attribute's ID
 * @property available how many can still be added to a cart
 */
data class FamilyProduct(val id: Uuid, val values: Map<Uuid, String>, val available: Int)

/**
 * Maps a product for its own page.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [ProductDetails], with its text, and its family's, in the first of [languages] each has
 */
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

/** The family as the product's page shows it, with its text in the first of [languages] it has */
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
