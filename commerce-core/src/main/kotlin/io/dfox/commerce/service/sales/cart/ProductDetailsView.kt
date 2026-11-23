package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.product.Product

/**
 * A product as its own page shows it: with how many can still be added to a cart, and the
 * [attributes] it has values for, so that they can be named. Attributes are never deleted, so it
 * has each of them.
 */
data class ProductDetailsView(
    val product: Product,
    val available: Int,
    val attributes: Map<AttributeId, Attribute>
)
