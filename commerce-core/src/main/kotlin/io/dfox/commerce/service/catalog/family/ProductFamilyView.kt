package io.dfox.commerce.service.catalog.family

import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.product.Product

/**
 * A family as an admin sees it.
 *
 * @property family the family
 * @property products each product it lists, in its order. One may not have joined it, if adding it
 * stopped part way.
 * @property attributes the attributes its products differ by, so that they can be named
 */
data class ProductFamilyView(
    val family: ProductFamily,
    val products: List<Product>,
    val attributes: Map<AttributeId, Attribute>
)
