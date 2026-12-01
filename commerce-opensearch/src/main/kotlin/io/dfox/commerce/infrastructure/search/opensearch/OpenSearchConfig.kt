package io.dfox.commerce.infrastructure.search.opensearch

/**
 * Where OpenSearch is, and which index the documents go in.
 *
 * @property url OpenSearch's address, such as `http://localhost:9200`
 * @property index the index's name, so that one application's documents never meet another's
 */
data class OpenSearchConfig(
    val url: String,
    val index: String = "commerce-products"
)
