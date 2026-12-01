package io.dfox.commerce.domain.operations.deadletter

import kotlin.time.Instant

/**
 * A dead letter's place in the list of those waiting, oldest first, which a page of them starts
 * after. Two can be set aside at the same moment, so the ID breaks the tie, which keeps every dead
 * letter's place distinct.
 *
 * @property deadLetteredAt when the record was set aside
 * @property deadLetterId the dead letter
 */
data class DeadLetterCursor(val deadLetteredAt: Instant, val deadLetterId: DeadLetterId) : Comparable<DeadLetterCursor> {

    /**
     * Compares two places, so that the older dead letter comes first.
     *
     * @param other the other place
     * @return less than zero if this comes first, more than zero if [other] does, or zero for the
     * same place
     */
    override fun compareTo(other: DeadLetterCursor): Int = OLDEST_FIRST.compare(this, other)

    /** Makes a cursor from a dead letter */
    companion object {
        private val OLDEST_FIRST = compareBy<DeadLetterCursor> { it.deadLetteredAt }.thenBy { it.deadLetterId.value }

        /**
         * Finds a dead letter's place in the list.
         *
         * @param deadLetter the dead letter
         * @return its place
         */
        fun of(deadLetter: DeadLetter): DeadLetterCursor = DeadLetterCursor(deadLetter.deadLetteredAt, deadLetter.id)
    }
}
