package io.dfox.commerce.domain.catalog.product

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.collect
import io.dfox.commerce.validation.forField

/**
 * A product's values for each attribute it has, such as Cotton and Leather for Material. That the
 * attributes exist is checked by whoever saves the product, since they're other aggregates.
 *
 * @property byAttribute the values for each attribute. An attribute with no values isn't kept, so
 * every set has at least one.
 */
@ConsistentCopyVisibility
data class ProductAttributes private constructor(
    val byAttribute: Map<AttributeId, Set<AttributeValue>>
) {
    init {
        if (byAttribute.values.any { it.isEmpty() }) {
            throw IllegalArgumentException("An attribute without values: $byAttribute")
        }
    }

    /** The attributes it has values for */
    val ids: Set<AttributeId>
        get() = byAttribute.keys

    /** Makes attributes from input */
    companion object {
        /** No attributes at all */
        val NONE = ProductAttributes(emptyMap())

        /**
         * Makes attributes from input. An attribute given no values is left out, and a value given
         * twice is kept once.
         *
         * @param values the values for each attribute
         * @return the attributes, or every [ValidationError] found, each under its attribute and
         * place, such as `<attributeId>.1` for the second value
         */
        fun parse(values: Map<AttributeId, List<String>>): Result<ProductAttributes, List<ValidationError>> =
            collect(
                values.map { (id, strings) ->
                    collect(strings.mapIndexed { index, string -> AttributeValue.of(string).forField(index.toString()) }) { valid ->
                        id to valid.toSet()
                    }.forField(id.toString())
                }
            ) { pairs -> ProductAttributes(pairs.filter { (_, valid) -> valid.isNotEmpty() }.toMap()) }
    }

    /**
     * Gives the product a family's values, each as the only one for its attribute.
     *
     * @param values the family's values for the product
     * @return these attributes, with each of [values] replacing what it had for that attribute
     */
    fun withValues(values: VariantValues): ProductAttributes =
        ProductAttributes(byAttribute + values.byAttribute.mapValues { (_, value) -> setOf(value) })

    /**
     * Turns the attributes back into input, for a product to check again.
     *
     * @return the values for each attribute, as text
     */
    fun toInput(): Map<AttributeId, List<String>> =
        byAttribute.mapValues { (_, values) -> values.map { it.value } }
}
