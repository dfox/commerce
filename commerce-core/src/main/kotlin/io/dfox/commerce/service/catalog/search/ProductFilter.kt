package io.dfox.commerce.service.catalog.search

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.domain.catalog.product.ProductAttributes
import io.dfox.commerce.validation.ValidationError

/**
 * The attribute values a shopper picked to narrow the list of products. A product matches if, for
 * each attribute, it has one of the values picked for it, so picking Blue and Red under Color
 * finds either, and picking Cotton under Material as well finds only those that are also cotton.
 */
@ConsistentCopyVisibility
data class ProductFilter private constructor(val byAttribute: Map<AttributeId, Set<AttributeValue>>) {
    fun matches(attributes: ProductAttributes): Boolean =
        byAttribute.all { (id, picked) -> attributes.byAttribute[id].orEmpty().any { it in picked } }

    companion object {
        /** The filter that every product matches, for a list with nothing picked */
        val NONE = ProductFilter(emptyMap())

        /**
         * Each value checked as a product's is, with problems reported under the attribute's ID
         * and the value's place. An attribute given no values is left out.
         */
        fun of(values: Map<AttributeId, List<String>>): Result<ProductFilter, List<ValidationError>> =
            ProductAttributes.parse(values).map { attributes -> ProductFilter(attributes.byAttribute) }
    }
}
