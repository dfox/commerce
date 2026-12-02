package io.dfox.commerce.infrastructure.search.opensearch

/**
 * Where OpenSearch is, and which index the documents go in.
 *
 * @property url OpenSearch's address, such as `http://localhost:9200`
 * @property index the index's name, so that one application's documents never meet another's. The
 * default has a number that goes up when the index changes in a way OpenSearch can't change in
 * place, such as how a field is analysed, so the next start makes a new index and builds it.
 */
data class OpenSearchConfig(
    val url: String,
    val index: String = "commerce-products-2"
)
