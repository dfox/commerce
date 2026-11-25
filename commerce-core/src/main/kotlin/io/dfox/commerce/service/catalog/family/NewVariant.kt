package io.dfox.commerce.service.catalog.family

import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import java.math.BigDecimal

/** A product to be made for a family, as it was given, with [values] for the attributes the family's products differ by */
data class NewVariant(
    val sku: String,
    val texts: Map<String, ProductTextInput>,
    val attributes: Map<AttributeId, List<String>>,
    val price: BigDecimal,
    val values: Map<AttributeId, String>
)
