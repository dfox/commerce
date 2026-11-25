package io.dfox.commerce.service.catalog.family

import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.product.Product

/**
 * A family as an admin sees it, with each of the [products] it lists, in its order, and the
 * [attributes] they differ by, so that they can be named. A product it lists may not have joined
 * it, if adding it stopped part way.
 */
data class ProductFamilyView(
    val family: ProductFamily,
    val products: List<Product>,
    val attributes: Map<AttributeId, Attribute>
)
