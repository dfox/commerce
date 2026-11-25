package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.product.Product

/**
 * One entry of the shop's list: a family, or a product that's in none, which [family] is null for.
 * [product] is the one it shows, with its photos, and [available] is how many can still be added
 * to a cart of every product it stands for.
 */
data class ListingView(
    val product: Product,
    val available: Int,
    val family: FamilyListing?
)

/** A family with its [products], in its order, and each attribute they differ by with the values they have for it */
data class FamilyListing(
    val family: ProductFamily,
    val products: List<Product>,
    val options: List<FamilyOption>
) {
    /** The least that any of the products costs */
    val lowestPrice: Money
        get() = products.minBy { it.price.amount }.price

    /** Whether the products don't all cost the same */
    val pricesDiffer: Boolean
        get() = products.any { it.price != lowestPrice }
}

/** Each of the values a family's products have for [attribute], such as Black and Red for Color, in the order its products first have them */
data class FamilyOption(val attribute: Attribute, val values: List<AttributeValue>)
