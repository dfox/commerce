package io.dfox.commerce.api

import io.dfox.commerce.service.sales.cart.FamilyListing
import io.dfox.commerce.service.sales.cart.ListingView
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * One entry of the shop's list. For a product that's in no [family], it's as [Product] gives it. A
 * family's has its own [name] and [description], the [id], [sku] and [photos] of the product that
 * shows for it, the least that any of its products costs, and how many are [available] of them all.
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

/** [products] are the family's, in its order, and [pricesDiffer] if they don't all cost the same */
data class ListingFamily(
    val id: Uuid,
    val products: List<Uuid>,
    val pricesDiffer: Boolean,
    val options: List<ListingOption>
)

/** How many values the family's products have for an attribute, with its [name] in the language the client asked for */
data class ListingOption(val attributeId: Uuid, val name: String, val count: Int)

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

private fun FamilyListing.toApi(languages: List<Locale.LanguageRange>): ListingFamily =
    ListingFamily(
        id = family.id.value,
        products = products.map { it.id.value },
        pricesDiffer,
        options = options.map { option ->
            ListingOption(option.attribute.id.value, option.attribute.names.nameFor(languages), option.values.size)
        }
    )
