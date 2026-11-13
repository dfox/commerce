package io.dfox.commerce.infrastructure.search

/**
 * The IDs of the documents a search found, in order. [next] is the last one's place, where the
 * following page starts, or null if this is the last page.
 */
data class SearchPage(val ids: List<String>, val next: SearchCursor?)
