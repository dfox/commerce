package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.ReservationId
import kotlin.time.Instant

/**
 * A reservation's place in the order reservations expire, soonest first. Two can expire at the
 * same moment, so the ID breaks the tie, which keeps every reservation's place distinct.
 */
data class ReservationCursor(val expiresAt: Instant, val reservationId: ReservationId) : Comparable<ReservationCursor> {

    override fun compareTo(other: ReservationCursor): Int = SOONEST_FIRST.compare(this, other)

    companion object {
        private val SOONEST_FIRST = compareBy<ReservationCursor> { it.expiresAt }.thenBy { it.reservationId.value }

        fun of(reservation: Reservation): ReservationCursor = ReservationCursor(reservation.expiresAt, reservation.id)
    }
}
