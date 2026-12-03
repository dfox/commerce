package io.dfox.commerce.infrastructure.search

import kotlin.time.Instant

/**
 * A record's place in the order a [RecordIndex] finds them in.
 *
 * @property writtenAt when its log took it
 * @property id its ID, which breaks a tie between records written at the same time
 */
data class RecordPlace(val writtenAt: Instant, val id: String)

/**
 * A page of the records a [RecordIndex] found.
 *
 * @property records the records, in order
 * @property next the last one's place, where the following page starts, or null if this is the last
 * page
 */
data class RecordPage(val records: List<RecordDocument>, val next: RecordPlace?)
