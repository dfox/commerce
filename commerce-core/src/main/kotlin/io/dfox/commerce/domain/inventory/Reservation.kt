package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.published.ProductId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import kotlin.time.Instant

/** Why stock stopped being held */
enum class ReleaseReason {
    /** Someone let it go, such as a shopper cancelling a checkout */
    REQUESTED,

    /** Its time ran out */
    EXPIRED
}

/**
 * How far a reservation has got. Each step is recorded before the products it changes, except
 * committing, which is recorded after, so a step that stopped part way can be found and finished.
 */
sealed interface ReservationStatus {
    /** Asked for, with its products still being held one by one */
    data object Holding : ReservationStatus

    /** Every product is held */
    data object Active : ReservationStatus

    /** Held past its expiry, because whoever holds it is about to buy it. Unpinning makes it active again. */
    data object Pinned : ReservationStatus

    /** Its stock was sold */
    data object Committed : ReservationStatus

    /**
     * Its stock was given back.
     *
     * @property reason why
     */
    data class Released(val reason: ReleaseReason) : ReservationStatus
}

/**
 * Some of one product to hold.
 *
 * @property productId the product
 * @property quantity how many
 */
data class ReservationLine(val productId: ProductId, val quantity: Int) {
    init {
        if (quantity < 1) {
            throw IllegalArgumentException("Invalid quantity: $quantity")
        }
    }
}

/**
 * A request to hold stock of several products together.
 *
 * @property id the reservation's ID, which [ReservationRepository.newId] chooses
 * @property holder whatever name the caller chose, such as a cart's ID, which means nothing to
 * inventory, except that a holder can only have one open reservation at a time, so two requests for
 * the same holder can't both hold stock
 * @property lines what to hold, each product once
 * @property expiresAt when the holds run out
 */
data class ReservationRequest(
    val id: ReservationId,
    val holder: String,
    val lines: List<ReservationLine>,
    val expiresAt: Instant
) {
    init {
        if (lines.isEmpty()) {
            throw IllegalArgumentException("Reservation has no lines: $id")
        }
        if (lines.distinctBy { it.productId }.size != lines.size) {
            throw IllegalArgumentException("Reservation repeats a product: $id")
        }
    }
}

/**
 * Stock held for a holder across several products, each of which holds its own part. This records
 * the whole: what was asked for, and how far holding, buying or letting it go has got, so a step
 * that stopped part way can be found and finished. Inventory doesn't know who the holder is or why
 * it's held.
 *
 * @property id the reservation's ID
 * @property version the sequence number of its latest event
 * @property holder the caller's name for whoever holds it, such as a cart's ID
 * @property lines what it holds, each product once
 * @property expiresAt when its holds run out, unless it's pinned
 * @property status how far it has got
 * @property requestedAt when it was asked for
 */
@ConsistentCopyVisibility
data class Reservation private constructor(
    val id: ReservationId,
    val version: Int,
    val holder: String,
    val lines: List<ReservationLine>,
    val expiresAt: Instant,
    val status: ReservationStatus,
    val requestedAt: Instant
) {
    /** Each product held, once, since no line repeats one */
    val productIds: Set<ProductId>
        get() = lines.map { it.productId }.toSet()

    /**
     * Says whether its time has run out while nothing was buying it.
     *
     * @param at the time to judge it by
     * @return true if it's holding or active, and [at] is on or after [expiresAt]
     */
    fun isExpiredAt(at: Instant): Boolean = isUnbought() && at >= expiresAt

    /**
     * Says whether it stops its holder making another. A pinned one is being bought, so it doesn't.
     *
     * @param at the time to judge it by
     * @return true if it's holding or active, and its time hasn't run out at [at]
     */
    fun isOpenAt(at: Instant): Boolean = isUnbought() && at < expiresAt

    private fun isUnbought() = status == ReservationStatus.Holding || status == ReservationStatus.Active

    /** Makes reservations, from their events or from what a store kept */
    companion object {
        /**
         * Asks for a new reservation, which holds nothing until each product holds its part.
         *
         * @param request what to hold, and for whom
         * @param at when it was asked for
         * @return the event that makes it, for the repository to save
         */
        fun request(request: ReservationRequest, at: Instant): ReservationRequested =
            ReservationRequested(
                request.id,
                createdAt = at,
                request.holder,
                request.lines,
                request.expiresAt
            )

        /**
         * Turns a reservation's request into the reservation.
         *
         * @param event the reservation's request
         * @return the reservation, still holding
         */
        fun applyRequested(event: ReservationRequested): Reservation =
            Reservation(
                event.reservationId,
                version = 0,
                event.holder,
                event.lines,
                event.expiresAt,
                ReservationStatus.Holding,
                requestedAt = event.createdAt
            )

        /**
         * Rebuilds a reservation from its events, which is how a past version is loaded.
         *
         * @param events the reservation's events, from its request, in order
         * @return the reservation as [events] leave it, or null if there are none
         * @throws IllegalStateException if the events don't start with [ReservationRequested] and follow on
         */
        fun replay(events: List<ReservationEvent>): Reservation? {
            val first = events.firstOrNull() ?: return null
            if (first !is ReservationRequested) {
                throw IllegalStateException("History doesn't start with ReservationRequested: ${first.reservationId}")
            }
            return events.drop(1).fold(applyRequested(first), Reservation::applyEvent)
        }

        /**
         * Rebuilds a reservation that a store kept, from the properties of the one it saved. Only
         * stores may call this (enforced by SourceRulesTest), since everything else changes it
         * through its events.
         *
         * @param id the reservation's ID
         * @param version the sequence number of its latest event
         * @param holder whoever holds it
         * @param lines what it holds
         * @param expiresAt when its holds run out
         * @param status how far it has got
         * @param requestedAt when it was asked for
         * @return the reservation
         * @throws IllegalArgumentException if what was kept isn't a valid reservation, which only
         * corrupted state could cause
         */
        fun restore(
            id: ReservationId,
            version: Int,
            holder: String,
            lines: List<ReservationLine>,
            expiresAt: Instant,
            status: ReservationStatus,
            requestedAt: Instant
        ): Reservation {
            if (version < 0) {
                throw IllegalArgumentException("Invalid version: $version")
            }
            // A request checks its lines, and every reservation starts as one
            val _ = ReservationRequest(id, holder, lines, expiresAt)
            return Reservation(
                id,
                version,
                holder,
                lines,
                expiresAt,
                status,
                requestedAt
            )
        }
    }

    /**
     * Records that every product holds its part, so the reservation is complete.
     *
     * @param at when the last one held it
     * @return [ReservationHeld], or [ReservationClosed] if it isn't holding
     */
    fun held(at: Instant): Result<ReservationHeld, InventoryError> =
        if (status == ReservationStatus.Holding) {
            Ok(ReservationHeld(id, sequenceNumber = version + 1, createdAt = at))
        }
        else {
            Err(ReservationClosed(status))
        }

    /**
     * Stops it expiring, while it's bought. One whose time has run out is closed, as if released.
     *
     * @param at when it was asked for
     * @return [ReservationPinned], or [ReservationBeingBought] or [ReservationClosed]
     */
    fun pin(at: Instant): Result<ReservationPinned, InventoryError> =
        when (status) {
            ReservationStatus.Active ->
                if (isExpiredAt(at)) {
                    Err(ReservationClosed(ReservationStatus.Released(ReleaseReason.EXPIRED)))
                }
                else {
                    Ok(ReservationPinned(id, sequenceNumber = version + 1, createdAt = at))
                }
            ReservationStatus.Pinned -> Err(ReservationBeingBought(id))
            // Holding was never returned to a caller, so nothing can be buying it
            ReservationStatus.Holding, ReservationStatus.Committed, is ReservationStatus.Released ->
                Err(ReservationClosed(status))
        }

    /**
     * Lets a pinned reservation expire again, still holding its stock, such as when a payment
     * didn't go through.
     *
     * @param at when it was asked for
     * @return [ReservationUnpinned], or [ReservationClosed] if it was committed or released
     * @throws IllegalStateException if it's holding or active, which indicates a bug because it
     * must be pinned first
     */
    fun unpin(at: Instant): Result<ReservationUnpinned, InventoryError> =
        when (status) {
            ReservationStatus.Pinned -> Ok(ReservationUnpinned(id, sequenceNumber = version + 1, createdAt = at))
            ReservationStatus.Holding, ReservationStatus.Active ->
                throw IllegalStateException("Reservation isn't pinned: $id")
            ReservationStatus.Committed, is ReservationStatus.Released -> Err(ReservationClosed(status))
        }

    /**
     * Records that its stock was sold.
     *
     * @param at when it was sold
     * @return [ReservationCommitted], or null if that's already recorded, or [ReservationClosed] if
     * it was released
     * @throws IllegalStateException if it's holding or active, which indicates a bug because it
     * must be pinned first
     */
    fun commit(at: Instant): Result<ReservationCommitted?, InventoryError> =
        when (status) {
            ReservationStatus.Pinned -> Ok(ReservationCommitted(id, sequenceNumber = version + 1, createdAt = at))
            ReservationStatus.Committed -> Ok(null)
            ReservationStatus.Holding, ReservationStatus.Active ->
                throw IllegalStateException("Reservation isn't pinned: $id")
            is ReservationStatus.Released -> Err(ReservationClosed(status))
        }

    /**
     * Gives its stock back. A pinned reservation can't be released, because it may already have
     * been paid for.
     *
     * @param reason why it's let go
     * @param at when it was let go
     * @return [ReservationReleased], or null if it was released already, which keeps the first
     * reason, or [ReservationBeingBought] or [ReservationClosed]
     */
    fun release(reason: ReleaseReason, at: Instant): Result<ReservationReleased?, InventoryError> =
        when (status) {
            ReservationStatus.Holding, ReservationStatus.Active ->
                Ok(ReservationReleased(id, sequenceNumber = version + 1, createdAt = at, reason))
            is ReservationStatus.Released -> Ok(null)
            ReservationStatus.Pinned -> Err(ReservationBeingBought(id))
            ReservationStatus.Committed -> Err(ReservationClosed(status))
        }

    /**
     * Applies one of the reservation's events, which is how it changes, both live and when its
     * events are replayed.
     *
     * @param event the event, which must be the reservation's next
     * @return the reservation after the event
     * @throws IllegalStateException if the event is another reservation's, isn't the next, or
     * moves it from a status it can't leave that way
     */
    fun applyEvent(event: ReservationEvent): Reservation {
        if (event.reservationId != id) {
            throw IllegalStateException("Event belongs to another reservation: Reservation: $id, Event: ${event.reservationId}")
        }
        if (event.sequenceNumber != version + 1) {
            throw IllegalStateException("Invalid sequence number: Version: $version, SequenceNumber: ${event.sequenceNumber}")
        }
        val next = when (event) {
            is ReservationRequested -> throw IllegalStateException("Reservation $id was requested twice")
            is ReservationHeld -> move(from = setOf(ReservationStatus.Holding), to = ReservationStatus.Active)
            is ReservationPinned -> move(from = setOf(ReservationStatus.Active), to = ReservationStatus.Pinned)
            is ReservationUnpinned -> move(from = setOf(ReservationStatus.Pinned), to = ReservationStatus.Active)
            is ReservationCommitted -> move(from = setOf(ReservationStatus.Pinned), to = ReservationStatus.Committed)
            is ReservationReleased ->
                move(from = setOf(ReservationStatus.Holding, ReservationStatus.Active), to = ReservationStatus.Released(event.reason))
        }
        return next.copy(version = event.sequenceNumber)
    }

    private fun move(from: Set<ReservationStatus>, to: ReservationStatus): Reservation {
        if (status !in from) {
            throw IllegalStateException("Reservation $id can't go from $status to $to")
        }
        return copy(status = to)
    }
}
