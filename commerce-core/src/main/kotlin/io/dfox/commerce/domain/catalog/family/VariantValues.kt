package io.dfox.commerce.domain.catalog.family

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.domain.catalog.product.ProductAttributes
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.collect
import io.dfox.commerce.validation.forField

/**
 * What sets one of a family's products apart from the others: its one value for each attribute
 * they differ by, such as Black for Color and M for Size. Two are equal if every value is.
 *
 * @property byAttribute the value for each attribute
 */
@ConsistentCopyVisibility
data class VariantValues private constructor(
    val byAttribute: Map<AttributeId, AttributeValue>
) {
    /** The attributes it has values for */
    val ids: Set<AttributeId>
        get() = byAttribute.keys

    /** Makes values from input or from a product's attributes */
    companion object {
        /**
         * Makes values from input.
         *
         * @param values the value for each attribute
         * @return the values, or every [ValidationError] found, each under its attribute's ID
         */
        fun parse(values: Map<AttributeId, String>): Result<VariantValues, List<ValidationError>> =
            collect(
                values.map { (id, string) ->
                    AttributeValue.of(string).map { valid -> id to valid }.forField(id.toString())
                }
            ) { pairs -> VariantValues(pairs.toMap()) }

        /**
         * Takes a product's values for some of its attributes.
         *
         * @param attributes the product's attributes
         * @param ids the attributes to take values for
         * @return its one value for each of [ids], or the ones of [ids] it doesn't have exactly one
         * value for
         */
        fun of(attributes: ProductAttributes, ids: Set<AttributeId>): Result<VariantValues, Set<AttributeId>> {
            val values = ids.mapNotNull { id ->
                attributes.byAttribute[id]?.singleOrNull()?.let { value -> id to value }
            }.toMap()
            val missing = ids - values.keys
            return if (missing.isEmpty()) Ok(VariantValues(values)) else Err(missing)
        }
    }
}
