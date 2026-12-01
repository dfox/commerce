package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.attribute.Attribute as DomainAttribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.product.ProductAttributes
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * A product's values for one attribute.
 *
 * @property attributeId the attribute
 * @property name the attribute's name, in the language the client asked for
 * @property values the product's values for it
 */
data class ProductAttribute(
    val attributeId: Uuid,
    val name: String,
    val values: List<String>
)

/**
 * A product's values for one attribute, as a client gives them.
 *
 * @property attributeId the attribute
 * @property values the product's values for it
 */
data class ProductAttributeInput(
    val attributeId: Uuid,
    val values: List<String>
)

/**
 * Maps a product's attributes for clients.
 *
 * @param attributes the attributes, by ID, which has every one the product has, since attributes are
 * never deleted
 * @param languages the languages the client asked for, in order of preference
 * @return each attribute's values, named in the first of [languages] it has, in the order of their
 * names
 * @throws IllegalStateException if [attributes] is missing one of the product's, which is a bug
 */
fun ProductAttributes.toApi(attributes: Map<AttributeId, DomainAttribute>, languages: List<Locale.LanguageRange>): List<ProductAttribute> =
    byAttribute.map { (id, values) ->
        val attribute = attributes[id] ?: throw IllegalStateException("No attribute $id, though attributes are never deleted")
        ProductAttribute(id.value, attribute.names.nameFor(languages), values.map { it.value })
    }.sortedBy { it.name }

/**
 * Turns a request's attributes into what a product is made or changed with.
 *
 * @return each attribute's values, with an attribute given twice keeping the values of both
 */
fun List<ProductAttributeInput>.toInput(): Map<AttributeId, List<String>> =
    groupBy({ AttributeId(it.attributeId) }, { it.values }).mapValues { (_, values) -> values.flatten() }
