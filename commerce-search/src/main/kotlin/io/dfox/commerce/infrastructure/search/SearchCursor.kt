package io.dfox.commerce.infrastructure.search

/** A document's place in one of an index's orders: its key for that order, then its ID */
data class SearchCursor(val sortKey: String, val id: String)
