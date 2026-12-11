package io.dfox.commerce.infrastructure.search.opensearch

/**
 * Where OpenSearch is, and which indexes the documents go in. Each name keeps one application's
 * documents from meeting another's, and the defaults have a number that goes up when an index
 * changes in a way OpenSearch can't change in place, such as how a field is analysed, so the next
 * start makes a new index and builds it.
 *
 * @property url OpenSearch's address, such as `http://localhost:9200`
 * @property index the product search's index
 * @property records the index of records by the work they were written for
 */
data class OpenSearchConfig(
    val url: String,
    val index: String = "commerce-products-3",
    val records: String = "commerce-records-1"
)
