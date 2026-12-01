package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.inventory.published.ReservationId
import com.github.michaelbull.result.Result
import kotlin.time.Instant

/** Where reservations are saved, as their events, and found again */
interface ReservationRepository {
    /**
     * Chooses an ID for a new reservation. The repository chooses it, so that it can keep a
     * holder's reservations together, which is how it knows whether the holder has one open.
     *
     * @param holder whoever will hold it
     * @return the ID
     */
    fun newId(holder: String): ReservationId

    /**
     * Finds a reservation as it is now.
     *
     * @param id the reservation's ID
     * @return the reservation, or null if there's no such reservation
     */
    suspend fun findReservation(id: ReservationId): Reservation?

    /**
     * Finds the reservations that are holding or held and whose time has run out, a page at a time.
     *
     * @param at the time to judge them by
     * @param after the place to start after, or null to start with the soonest
     * @param size the most reservations the page holds
     * @return a page of reservations due to expire at [at], soonest first
     */
    suspend fun findDue(at: Instant, after: ReservationCursor?, size: Int): Page<Reservation, ReservationCursor>

    /**
     * Saves an event, if the reservation is still at the version its command was handled on. A new
     * one is refused with [ActiveReservationExists] if its holder has another that's open when
     * it's requested, which no one reservation could check on its own.
     *
     * @param event the event to save
     * @return nothing if it's saved, or a [ReservationRepositoryError] saying why it wasn't
     */
    suspend fun save(event: ReservationEvent): Result<Unit, ReservationRepositoryError>
}
