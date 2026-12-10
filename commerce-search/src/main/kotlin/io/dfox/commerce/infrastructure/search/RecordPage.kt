package io.dfox.commerce.infrastructure.search

import kotlin.time.Instant

/**
 * A record's place in the order a [RecordIndex] finds them in.
 *
 * @property writtenAt when it was written, as its writer stamped it, which for an aggregate's event is when the
 * command that saved it was sent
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
