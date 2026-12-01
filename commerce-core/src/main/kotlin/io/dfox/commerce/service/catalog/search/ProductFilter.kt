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
 *
 * @property byAttribute the values picked for each attribute
 */
@ConsistentCopyVisibility
data class ProductFilter private constructor(val byAttribute: Map<AttributeId, Set<AttributeValue>>) {
    /**
     * Says whether a product matches the filter.
     *
     * @param attributes the product's attributes
     * @return true if, for each attribute picked, the product has one of the values picked
     */
    fun matches(attributes: ProductAttributes): Boolean =
        byAttribute.all { (id, picked) -> attributes.byAttribute[id].orEmpty().any { it in picked } }

    /** Makes filters from input */
    companion object {
        /** The filter that every product matches, for a list with nothing picked */
        val NONE = ProductFilter(emptyMap())

        /**
         * Makes a filter from input, each value checked as a product's is. An attribute given no
         * values is left out.
         *
         * @param values the values picked for each attribute
         * @return the filter, or every [ValidationError] found, each under the attribute's ID and
         * the value's place
         */
        fun of(values: Map<AttributeId, List<String>>): Result<ProductFilter, List<ValidationError>> =
            ProductAttributes.parse(values).map { attributes -> ProductFilter(attributes.byAttribute) }
    }
}
