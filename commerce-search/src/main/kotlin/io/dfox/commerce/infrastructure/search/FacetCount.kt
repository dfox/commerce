package io.dfox.commerce.infrastructure.search

/**
 * How many groups of documents have a value for a facet.
 *
 * @property value the value
 * @property count how many groups have it
 */
data class FacetCount(val value: String, val count: Int)
