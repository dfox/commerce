package io.dfox.commerce

import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.messaging.topics

/**
 * The application on the test's own topics and search index, as one node that owns every
 * stream, saving through the test's aggregates and reading its sales report
 */
fun TestServers.dependencies(): Dependencies = Dependencies(topics(), searchIndex(IndexedProductSearch.SORTS), aggregates, salesReport)
