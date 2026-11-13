package io.dfox.commerce.service.catalog.search

import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * Where products are found by SKU, name or description, narrowed by their attributes, and listed
 * by name. It's
 * a read model kept up to date from the products topic, so it can be thrown away and built again
 * at any time. It only finds
 * IDs: whoever shows the products loads them, so what's shown is never out of date, even though
 * the search can lag the products saved.
 */
interface ProductSearch {
    /**
     * Up to [size] of the products that [query] and [filter] match, after [after], or from the
     * first if it's null. Those that [query] matches by SKU or name come first, then those it only
     * matches with the help of their descriptions, each in order of their names in [language], then
     * their SKUs. A new product, or a change to its text or an attribute, can take a moment to
     * show, so a product that no longer matches can still be found until then.
     */
    suspend fun search(
        query: ProductQuery,
        filter: ProductFilter,
        language: SortLanguage,
        after: ProductCursor?,
        size: Int
    ): Page<ProductId, ProductCursor>

    /**
     * How many of the products that [query] matches have each value of each attribute. Each
     * attribute's counts are narrowed by what [filter] picks for the other attributes, but not by
     * what it picks for that one, so a value says how many products picking it as well would give.
     * Each attribute has up to [limit] values, those most products have first, then by value. A
     * value no product has isn't counted, and an attribute no product has isn't either.
     */
    suspend fun countValues(query: ProductQuery, filter: ProductFilter, limit: Int): Map<AttributeId, List<AttributeValueCount>>

    /** Writes every product into the search again, from the products topic, and returns how many there were */
    suspend fun rebuild(): Int
}
