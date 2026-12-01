package io.dfox.commerce.service.catalog.search

import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * A product's place in a list that [ProductSearch] ordered, which a page starts after. A cursor
 * from a list in one [SortLanguage] still reads in another, but starts at a place that means
 * little there.
 *
 * @property rank how well it matched
 * @property key how the search sorts it, which only the search reads
 * @property productId the product, which breaks a tie
 */
data class ProductCursor(
    val rank: Int,
    val key: String,
    val productId: ProductId
)
