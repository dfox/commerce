package io.dfox.commerce.infrastructure.search

/**
 * A document's place in a list that one of an index's orders sorted.
 *
 * @property rank how well it matched, such as [SearchIndex.TEXT_RANK], which comes first
 * @property sortKey its key for that order, which comes next
 * @property id its ID, or its group's in a grouped list, which breaks a tie
 */
data class SearchCursor(val rank: Int, val sortKey: String, val id: String)
