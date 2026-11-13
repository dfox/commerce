package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.attribute.Attribute as DomainAttribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.product.ProductAttributes
import java.util.Locale
import kotlin.uuid.Uuid

/** A product's values for one attribute, with the attribute's [name] in the language the client asked for */
data class ProductAttribute(
    val attributeId: Uuid,
    val name: String,
    val values: List<String>
)

/** A product's values for one attribute, as a client gives them */
data class ProductAttributeInput(
    val attributeId: Uuid,
    val values: List<String>
)

/**
 * Each attribute's values, named from [attributes], in the order of their names. Attributes are
 * never deleted, so [attributes] has every one the product has.
 */
fun ProductAttributes.toApi(attributes: Map<AttributeId, DomainAttribute>, languages: List<Locale.LanguageRange>): List<ProductAttribute> =
    byAttribute.map { (id, values) ->
        val attribute = attributes[id] ?: throw IllegalStateException("No attribute $id, though attributes are never deleted")
        ProductAttribute(id.value, attribute.names.nameFor(languages), values.map { it.value })
    }.sortedBy { it.name }

/** Each attribute's values, with an attribute given twice keeping the values of both */
fun List<ProductAttributeInput>.toInput(): Map<AttributeId, List<String>> =
    groupBy({ AttributeId(it.attributeId) }, { it.values }).mapValues { (_, values) -> values.flatten() }
