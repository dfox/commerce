package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * A product as its own page shows it.
 *
 * @property product the product
 * @property available how many can still be added to a cart
 * @property attributes each attribute the product has values for, so that they can be named.
 * Attributes are never deleted, so it has each of them.
 * @property family the product's family, or null if it's in none
 */
data class ProductDetailsView(
    val product: Product,
    val available: Int,
    val attributes: Map<AttributeId, Attribute>,
    val family: FamilyDetailsView?
)

/**
 * A family as one of its products' pages shows it.
 *
 * @property listing the family, as the shop lists it
 * @property available how many of each of its products can still be added to a cart
 */
data class FamilyDetailsView(val listing: FamilyListing, val available: Map<ProductId, Int>)
