package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.inventory.StockLevel
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.product.Product

/**
 * A product as an admin sees it.
 *
 * @property product the product
 * @property stock its stock
 * @property attributes each attribute it has values for, so that they can be named. Attributes are
 * never deleted, so it has each of them.
 */
data class AdminProductView(
    val product: Product,
    val stock: StockLevel,
    val attributes: Map<AttributeId, Attribute>
)
