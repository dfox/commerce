package io.dfox.commerce.service.catalog.search

import kotlin.uuid.Uuid

/**
 * A listing's place in a list that [ProductSearch] ordered, as a [ProductCursor] is a product's.
 * [listingId] breaks a tie, and is the family's ID, or the product's if it's in none.
 */
data class ListingCursor(
    val rank: Int,
    val key: String,
    val listingId: Uuid
)
