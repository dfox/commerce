package io.dfox.commerce.service.catalog.search

import kotlin.uuid.Uuid

/**
 * A listing's place in a list that [ProductSearch] ordered, as a [ProductCursor] is a product's.
 *
 * @property rank how well it matched
 * @property key how the search sorts it, which only the search reads
 * @property listingId the family's ID, or the product's if it's in none, which breaks a tie
 */
data class ListingCursor(
    val rank: Int,
    val key: String,
    val listingId: Uuid
)
