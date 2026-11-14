package io.dfox.commerce.infrastructure.catalog.search

import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.search.SearchIndex
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.service.catalog.search.AttributeValueCount
import io.dfox.commerce.service.catalog.search.ProductCursor
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.ProductSearch
import io.dfox.commerce.service.catalog.search.SortLanguage

/**
 * A search that indexes everything in [products] into [index] before each search, and waits until
 * the index shows it, so it's never behind the catalog, for tests that aren't about how the search lags
 */
class CaughtUpProductSearch(
    products: EventLog<ProductEvent>,
    productRepository: ProductRepository,
    private val index: SearchIndex
) : ProductSearch {
    private val search = IndexedProductSearch(products, productRepository, index, serviceLog = RecordingServiceLog())

    /** Indexes what's in the topic, which a poll may not have all of yet, and waits until a search finds it */
    private suspend fun catchUp() {
        do {
            val _ = search.subscription.runOnce()
        } while (search.subscription.progress().backlog > 0)
        index.refresh()
    }

    override suspend fun search(
        query: ProductQuery,
        filter: ProductFilter,
        language: SortLanguage,
        after: ProductCursor?,
        size: Int
    ): Page<ProductId, ProductCursor> {
        catchUp()
        return search.search(
            query,
            filter,
            language,
            after,
            size
        )
    }

    override suspend fun countValues(query: ProductQuery, filter: ProductFilter, limit: Int): Map<AttributeId, List<AttributeValueCount>> {
        catchUp()
        return search.countValues(query, filter, limit)
    }

    override suspend fun rebuild(): Int = search.rebuild()
}
