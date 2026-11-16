package io.dfox.commerce

import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.messaging.topics

/**
 * The application on the test's own topics, store and search index, as one node that owns every
 * stream, saving through the test's aggregates
 */
fun TestServers.dependencies(): Dependencies = Dependencies(topics(), store, searchIndex(IndexedProductSearch.SORTS), aggregates)
