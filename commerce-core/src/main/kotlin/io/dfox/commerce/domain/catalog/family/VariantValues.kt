package io.dfox.commerce.domain.catalog.family

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.collect
import io.dfox.commerce.validation.forField

/**
 * What sets one of a family's products apart from the others: its one value for each attribute
 * they differ by, such as Black for Color and M for Size. Two are equal if every value is.
 */
@ConsistentCopyVisibility
data class VariantValues private constructor(
    val byAttribute: Map<AttributeId, AttributeValue>
) {
    val ids: Set<AttributeId>
        get() = byAttribute.keys

    companion object {
        /** Checks each value, reporting a problem under its attribute's ID */
        fun parse(values: Map<AttributeId, String>): Result<VariantValues, List<ValidationError>> =
            collect(
                values.map { (id, string) ->
                    AttributeValue.of(string).map { valid -> id to valid }.forField(id.toString())
                }
            ) { pairs -> VariantValues(pairs.toMap()) }
    }
}
