package io.dfox.commerce.infrastructure.catalog.search

import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.search.InMemorySearchIndex
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.service.catalog.search.AttributeValueCount
import io.dfox.commerce.service.catalog.search.ProductCursor
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.ProductSearch
import io.dfox.commerce.service.catalog.search.SortLanguage

/**
 * A search in memory that indexes what's new in [products] before each search, so it's never behind
 * the catalog, for tests that aren't about how the search lags
 */
class CaughtUpProductSearch(products: EventLog<ProductEvent>, productRepository: ProductRepository) : ProductSearch {
    private val search = IndexedProductSearch(
        products,
        productRepository,
        index = InMemorySearchIndex(IndexedProductSearch.SORTS),
        serviceLog = RecordingServiceLog()
    )

    override suspend fun search(
        query: ProductQuery,
        filter: ProductFilter,
        language: SortLanguage,
        after: ProductCursor?,
        size: Int
    ): Page<ProductId, ProductCursor> {
        val _ = search.subscription.runOnce()
        return search.search(
            query,
            filter,
            language,
            after,
            size
        )
    }

    override suspend fun countValues(query: ProductQuery, filter: ProductFilter, limit: Int): Map<AttributeId, List<AttributeValueCount>> {
        val _ = search.subscription.runOnce()
        return search.countValues(query, filter, limit)
    }

    override suspend fun rebuild(): Int = search.rebuild()
}
