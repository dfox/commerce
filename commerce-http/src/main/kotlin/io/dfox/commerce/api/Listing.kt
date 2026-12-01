package io.dfox.commerce.api

import io.dfox.commerce.service.sales.cart.FamilyListing
import io.dfox.commerce.service.sales.cart.ListingView
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * One entry of the shop's list. For a product that's in no [family], it's as [Product] gives it. A
 * family's shows one of its products for it.
 *
 * @property id the product's ID, which for a family is the one that shows for it
 * @property sku the product's SKU
 * @property name its name, or the family's, in the language the client asked for
 * @property description its description, or the family's, in the language the client asked for
 * @property price what it costs, or for a family, the least that any of its products costs
 * @property available how many can be added to a cart, or for a family, how many of them all
 * @property photos the product's photos, in the order they show
 * @property family the family it shows, or null if it's in none
 */
data class Listing(
    val id: Uuid,
    val sku: String,
    val name: String,
    val description: String,
    val price: Money,
    val available: Int,
    val photos: List<Photo>,
    val family: ListingFamily?
)

/**
 * The family a listing shows.
 *
 * @property id the family's ID
 * @property products the family's products, in its order
 * @property pricesDiffer whether its products don't all cost the same
 * @property options the attributes its products differ by
 */
data class ListingFamily(
    val id: Uuid,
    val products: List<Uuid>,
    val pricesDiffer: Boolean,
    val options: List<ListingOption>
)

/**
 * An attribute a family's products differ by.
 *
 * @property attributeId the attribute
 * @property name its name, in the language the client asked for
 * @property count how many values the family's products have for it
 */
data class ListingOption(val attributeId: Uuid, val name: String, val count: Int)

/**
 * Maps an entry of the shop's list for clients.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [Listing], with its text in the first of [languages] it has
 */
fun ListingView.toApi(languages: List<Locale.LanguageRange>): Listing {
    val text = (family?.family?.translations ?: product.translations).textFor(languages)
    return Listing(
        id = product.id.value,
        sku = product.sku.value,
        name = text.name,
        description = text.description,
        price = (family?.lowestPrice ?: product.price).toApi(),
        available,
        photos = product.photos.toApi(product.translations.textFor(languages).name),
        family = family?.toApi(languages)
    )
}

/** The family a listing shows, with each option named in the first of [languages] it has */
private fun FamilyListing.toApi(languages: List<Locale.LanguageRange>): ListingFamily =
    ListingFamily(
        id = family.id.value,
        products = products.map { it.id.value },
        pricesDiffer,
        options = options.map { option ->
            ListingOption(option.attribute.id.value, option.attribute.names.nameFor(languages), option.values.size)
        }
    )
