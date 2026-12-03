# Module commerce-opensearch

`OpenSearchIndex`, the product search's index on OpenSearch, and `OpenSearchRecordIndex`, the index of records, both spoken to over its REST API, which `OPENSEARCH_URL` locates. Its test fixtures hold `OpenSearchTestServer`.

# Package io.dfox.commerce.infrastructure.search.opensearch

The indexes on OpenSearch: the product search's, which reads each language's text with OpenSearch's analyzers for it, and the records', which only compares keywords whole.
