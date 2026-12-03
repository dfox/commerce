package io.dfox.commerce

import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.messaging.SoleSweeper
import io.dfox.commerce.infrastructure.messaging.Sweeper
import io.dfox.commerce.infrastructure.messaging.Topics
import io.dfox.commerce.infrastructure.messaging.topics

/**
 * The application on the test's own topics, indexes and photo store, as a node that sweeps as [sweeper]
 * says, which is always unless a test says otherwise, saving through the test's aggregates and
 * reading its sales report. A test that wraps a log gives its own [topics].
 */
fun TestServers.dependencies(sweeper: Sweeper = SoleSweeper, topics: Topics = topics(sweeper)): Dependencies =
    Dependencies(topics, searchIndex(IndexedProductSearch.SORTS), recordIndex(), photoStore, aggregates, salesReport)
