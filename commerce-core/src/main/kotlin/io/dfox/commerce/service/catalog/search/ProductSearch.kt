package io.dfox.commerce.service.catalog.search

import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * Where products are found by SKU or name, and listed by name. It's a read model kept up to date
 * from the products topic, so it can be thrown away and built again at any time. It only finds
 * IDs: whoever shows the products loads them, so what's shown is never out of date, even though
 * the search can lag the products saved.
 */
interface ProductSearch {
    /**
     * Up to [size] of the products that [query] matches, in order of their names in [language],
     * then their SKUs, after [after], or from the first if it's null. A new product, or a change to
     * a name, can take a moment to show, so a product that no longer matches can still be found
     * until then.
     */
    suspend fun search(query: ProductQuery, language: SortLanguage, after: ProductCursor?, size: Int): Page<ProductId, ProductCursor>

    /** Writes every product into the search again, from the products topic, and returns how many there were */
    suspend fun rebuild(): Int
}
