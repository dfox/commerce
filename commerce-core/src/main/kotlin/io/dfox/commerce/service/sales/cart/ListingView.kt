package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.product.Product

/**
 * One entry of the shop's list: a family, or a product that's in none.
 *
 * @property product the product it shows, with its photos, which for a family is the first that
 * matches what the shopper picked
 * @property available how many can still be added to a cart, of every product it stands for
 * @property family the family, or null for a product that's in none
 */
data class ListingView(
    val product: Product,
    val available: Int,
    val family: FamilyListing?
)

/**
 * A family as the shop lists it.
 *
 * @property family the family
 * @property products its products, in its order
 * @property options each attribute its products differ by, with the values they have for it
 */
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

/**
 * An attribute a family's products differ by.
 *
 * @property attribute the attribute, such as Color
 * @property values the values its products have for it, such as Black and Red, in the order its
 * products first have them
 */
data class FamilyOption(val attribute: Attribute, val values: List<AttributeValue>)
