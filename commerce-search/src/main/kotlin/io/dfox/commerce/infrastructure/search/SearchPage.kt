package io.dfox.commerce.infrastructure.search

/**
 * A page of the documents a search found.
 *
 * @property ids the documents' IDs, in order
 * @property next the last one's place, where the following page starts, or null if this is the
 * last page
 */
data class SearchPage(val ids: List<String>, val next: SearchCursor?)
