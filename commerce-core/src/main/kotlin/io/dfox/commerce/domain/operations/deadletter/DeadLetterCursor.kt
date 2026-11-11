package io.dfox.commerce.domain.operations.deadletter

import kotlin.time.Instant

/**
 * A dead letter's place in the list of those waiting, oldest first. Two can be set aside at the
 * same moment, so the ID breaks the tie, which keeps every dead letter's place distinct.
 */
data class DeadLetterCursor(val deadLetteredAt: Instant, val deadLetterId: DeadLetterId) : Comparable<DeadLetterCursor> {

    override fun compareTo(other: DeadLetterCursor): Int = OLDEST_FIRST.compare(this, other)

    companion object {
        private val OLDEST_FIRST = compareBy<DeadLetterCursor> { it.deadLetteredAt }.thenBy { it.deadLetterId.value }

        fun of(deadLetter: DeadLetter): DeadLetterCursor = DeadLetterCursor(deadLetter.deadLetteredAt, deadLetter.id)
    }
}
