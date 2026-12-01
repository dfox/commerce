package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.ReservationId
import kotlin.time.Instant

/**
 * A reservation's place in the order reservations expire, soonest first, which a page of
 * reservations starts after. Two can expire at the same moment, so the ID breaks the tie, which
 * keeps every reservation's place distinct.
 *
 * @property expiresAt when the reservation expires
 * @property reservationId the reservation
 */
data class ReservationCursor(val expiresAt: Instant, val reservationId: ReservationId) : Comparable<ReservationCursor> {

    /**
     * Compares two places, so that the reservation that expires sooner comes first.
     *
     * @param other the other place
     * @return less than zero if this comes first, more than zero if [other] does, or zero for the
     * same place
     */
    override fun compareTo(other: ReservationCursor): Int = SOONEST_FIRST.compare(this, other)

    /** Makes a cursor from a reservation */
    companion object {
        private val SOONEST_FIRST = compareBy<ReservationCursor> { it.expiresAt }.thenBy { it.reservationId.value }

        /**
         * Finds a reservation's place in the order.
         *
         * @param reservation the reservation
         * @return its place
         */
        fun of(reservation: Reservation): ReservationCursor = ReservationCursor(reservation.expiresAt, reservation.id)
    }
}
