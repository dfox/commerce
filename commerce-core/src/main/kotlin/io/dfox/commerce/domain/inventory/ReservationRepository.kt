package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.inventory.published.ReservationId
import com.github.michaelbull.result.Result
import kotlin.time.Instant

interface ReservationRepository {
    /**
     * An ID for a new reservation for [holder]. The repository chooses it, so that it can keep a
     * holder's reservations together, which is how it knows whether the holder has one open.
     */
    fun newId(holder: String): ReservationId

    suspend fun findReservation(id: ReservationId): Reservation?

    /**
     * Up to [size] reservations that are holding or held and whose time has run out at [at],
     * soonest first, starting after [after], or with the soonest if it's null
     */
    suspend fun findDue(at: Instant, after: ReservationCursor?, size: Int): Page<Reservation, ReservationCursor>

    /**
     * The reservation's saved events from [fromSequenceNumber] to [toSequenceNumber], in order, or to
     * its latest if that's earlier. Empty if there are none, which includes a reservation that
     * doesn't exist.
     */
    suspend fun findEvents(
        reservationId: ReservationId,
        fromSequenceNumber: Int,
        toSequenceNumber: Int = Int.MAX_VALUE
    ): List<ReservationEvent>

    /** The reservation as it was at [version]. Null if it doesn't exist or never had that version. */
    suspend fun findVersion(id: ReservationId, version: Int): Reservation?

    /**
     * Saves [event] if the reservation is still at the version its command was handled on. A new
     * one is refused with [ActiveReservationExists] if its holder has another that's open when
     * it's requested, which no one reservation could check on its own.
     */
    suspend fun save(event: ReservationEvent): Result<Unit, ReservationRepositoryError>
}
