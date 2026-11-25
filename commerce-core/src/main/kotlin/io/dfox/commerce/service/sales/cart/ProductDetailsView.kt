package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * A product as its own page shows it: with how many can still be added to a cart, and the
 * [attributes] it has values for, so that they can be named, and its [family], or null if it's in
 * none. Attributes are never deleted, so it has each of them.
 */
data class ProductDetailsView(
    val product: Product,
    val available: Int,
    val attributes: Map<AttributeId, Attribute>,
    val family: FamilyDetailsView?
)

/** A family as one of its products' pages shows it: [listing], with how many of each of its products are [available] */
data class FamilyDetailsView(val listing: FamilyListing, val available: Map<ProductId, Int>)
