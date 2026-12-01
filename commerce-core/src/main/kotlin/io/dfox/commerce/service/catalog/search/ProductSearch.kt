package io.dfox.commerce.service.catalog.search

import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * Where products are found by SKU, name or description, narrowed by their attributes, and listed
 * by name. It's a read model kept up to date from the products and product families topics, so it
 * can be thrown away and built again at any time. It only finds IDs: whoever shows the products
 * loads them, so what's shown is never out of date, even though the search can lag the products
 * saved.
 */
interface ProductSearch {
    /**
     * Finds a page of the products that match. Those that [query] matches by SKU or name come
     * first, then those it only matches with the help of their descriptions, each in order of their
     * names in [language], then their SKUs. A new product, or a change to its text or an attribute,
     * can take a moment to show, so a product that no longer matches can still be found until then.
     *
     * @param query what was typed
     * @param filter the attribute values picked
     * @param language the language whose names the list is in order of
     * @param after the place to start after, or null to start with the first
     * @param size the most products the page holds
     * @return a page of the products' IDs, with where the next page starts
     */
    suspend fun search(
        query: ProductQuery,
        filter: ProductFilter,
        language: SortLanguage,
        after: ProductCursor?,
        size: Int
    ): Page<ProductId, ProductCursor>

    /**
     * Finds a page of the listings that match, as [search] finds products. A listing is a family,
     * or a product that's in none, and it's found if one of its products matches both [query] and
     * [filter]. It comes as high as the best of its products does, in order of the family's name.
     *
     * @param query what was typed
     * @param filter the attribute values picked
     * @param language the language whose names the list is in order of
     * @param after the place to start after, or null to start with the first
     * @param size the most listings the page holds
     * @return a page of listings, each as the ID of one of its products, with where the next page
     * starts
     */
    suspend fun searchListings(
        query: ProductQuery,
        filter: ProductFilter,
        language: SortLanguage,
        after: ListingCursor?,
        size: Int
    ): Page<ProductId, ListingCursor>

    /**
     * Counts how many of the listings that [query] matches have each value of each attribute, which
     * a family does if one of its products that matches has it. Each attribute's counts are
     * narrowed by what [filter] picks for the other attributes, but not by what it picks for that
     * one, so a value says how many listings picking it as well would give.
     *
     * @param query what was typed
     * @param filter the attribute values picked
     * @param limit the most values to count for each attribute
     * @return each attribute's values, those most listings have first, then by value, leaving out a
     * value no product has, and an attribute no product has
     */
    suspend fun countValues(query: ProductQuery, filter: ProductFilter, limit: Int): Map<AttributeId, List<AttributeValueCount>>

    /**
     * Writes every product into the search again, from the products topic.
     *
     * @return how many products were written
     */
    suspend fun rebuild(): Int
}
