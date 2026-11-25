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
 * A product's values for each attribute it has, such as Cotton and Leather for Material. An
 * attribute it has no values for isn't kept, so every set here has at least one value. That the
 * attributes exist is checked by whoever saves the product, since they're other aggregates.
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

    val ids: Set<AttributeId>
        get() = byAttribute.keys

    companion object {
        val NONE = ProductAttributes(emptyMap())

        /**
         * Checks each value, reporting a problem under its attribute and place, such as
         * `<attributeId>.1` for the second value. An attribute given no values is left out, and a
         * value given twice is kept once.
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

    /** These with each of [values] as the only one for its attribute */
    fun withValues(values: VariantValues): ProductAttributes =
        ProductAttributes(byAttribute + values.byAttribute.mapValues { (_, value) -> setOf(value) })

    /** The values as they'd be given, for a product to check again */
    fun toInput(): Map<AttributeId, List<String>> =
        byAttribute.mapValues { (_, values) -> values.map { it.value } }
}
