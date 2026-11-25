package io.dfox.commerce.infrastructure.search

/**
 * A document's place in a list that one of an index's orders sorted: how well it matched, such
 * as [SearchIndex.TEXT_RANK], then its key for that order, then its ID, or its group's in a
 * grouped list
 */
data class SearchCursor(val rank: Int, val sortKey: String, val id: String)
