package io.dfox.commerce.service.backoffice

import kotlin.time.Instant

/**
 * A place in a page of [Records], which are in the order they were written.
 *
 * @property writtenAt when the last record of the page was written
 * @property id that record's ID, which breaks a tie between records written at the same time
 */
data class RecordCursor(val writtenAt: Instant, val id: String)
