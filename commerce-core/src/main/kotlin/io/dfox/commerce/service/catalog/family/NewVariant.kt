package io.dfox.commerce.service.catalog.family

import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import java.math.BigDecimal

/**
 * A product to be made for a family, as it was given.
 *
 * @property sku its SKU
 * @property texts its name and description for each language tag
 * @property attributes its values for its other attributes
 * @property price what it costs, in dollars
 * @property values its value for each attribute the family's products differ by
 */
data class NewVariant(
    val sku: String,
    val texts: Map<String, ProductTextInput>,
    val attributes: Map<AttributeId, List<String>>,
    val price: BigDecimal,
    val values: Map<AttributeId, String>
)
