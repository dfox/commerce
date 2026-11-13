package io.dfox.commerce.infrastructure.search.opensearch

/**
 * Where OpenSearch is, such as `http://localhost:9200`, and the name of the index the documents go
 * in, so that one application's documents never meet another's
 */
data class OpenSearchConfig(
    val url: String,
    val index: String = "commerce-products"
)
