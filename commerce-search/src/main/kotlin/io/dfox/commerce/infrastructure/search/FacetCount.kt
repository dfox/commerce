package io.dfox.commerce.infrastructure.search

/** How many groups of documents have [value] for a facet */
data class FacetCount(val value: String, val count: Int)
