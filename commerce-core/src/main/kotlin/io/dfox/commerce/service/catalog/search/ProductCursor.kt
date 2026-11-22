package io.dfox.commerce.service.catalog.search

import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * A product's place in a list that [ProductSearch] ordered. [rank] is how well it matched, and
 * [key] is how the search sorts it, which only the search reads, and [productId] breaks a tie. A
 * cursor from a list in one [SortLanguage] still reads in another, but starts at a place that
 * means little there.
 */
data class ProductCursor(
    val rank: Int,
    val key: String,
    val productId: ProductId
)
