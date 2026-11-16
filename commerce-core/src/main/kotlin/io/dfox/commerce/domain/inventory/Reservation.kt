package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.published.ProductId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import kotlin.time.Instant

/** Why stock stopped being held: someone let it go, or its time ran out */
enum class ReleaseReason {
    REQUESTED,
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

    data object Committed : ReservationStatus

    data class Released(val reason: ReleaseReason) : ReservationStatus
}

data class ReservationLine(val productId: ProductId, val quantity: Int) {
    init {
        if (quantity < 1) {
            throw IllegalArgumentException("Invalid quantity: $quantity")
        }
    }
}

/**
 * Stock to hold for [holder] until [expiresAt]. The holder is whatever name the caller chose, such
 * as a cart's ID, and means nothing to inventory, except that a holder can only have one open
 * reservation at a time, so two requests for the same holder can't both hold stock.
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
 * Stock held for [holder] across several products, each of which holds its own part. This records
 * the whole: what was asked for, when ([requestedAt]), and how far holding, buying or letting it go
 * has got. A pinned one is being bought, so it doesn't stop its holder reserving again.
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

    /** Whether its time has run out at [at] while nothing was buying it */
    fun isExpiredAt(at: Instant): Boolean = isUnbought() && at >= expiresAt

    /** Whether it stops its holder making another at [at]: it's holding or held, and its time hasn't run out */
    fun isOpenAt(at: Instant): Boolean = isUnbought() && at < expiresAt

    private fun isUnbought() = status == ReservationStatus.Holding || status == ReservationStatus.Active

    companion object {
        fun request(request: ReservationRequest, at: Instant): ReservationRequested =
            ReservationRequested(
                request.id,
                createdAt = at,
                request.holder,
                request.lines,
                request.expiresAt
            )

        fun applyRequested(event: ReservationRequested) =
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
         * The reservation as [events] leave it, which is how a past version is loaded. Null if
         * there are no events.
         *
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
         * A reservation a store kept, from the properties of one it saved. Only stores may call
         * this (enforced by SourceRulesTest), since everything else changes it through its events.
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

    /** Every product holds its part, so the reservation is complete */
    fun held(at: Instant): Result<ReservationHeld, InventoryError> =
        if (status == ReservationStatus.Holding) {
            Ok(ReservationHeld(id, sequenceNumber = version + 1, createdAt = at))
        }
        else {
            Err(ReservationClosed(status))
        }

    /** Stops it expiring, while it's bought. One whose time has run out is closed, as if released. */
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
     * Records that its stock was sold, or nothing if that's already recorded
     *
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
     * Gives its stock back, or nothing if it already has, which keeps the first reason. A pinned
     * reservation can't be released, because it may already have been paid for.
     */
    fun release(reason: ReleaseReason, at: Instant): Result<ReservationReleased?, InventoryError> =
        when (status) {
            ReservationStatus.Holding, ReservationStatus.Active ->
                Ok(ReservationReleased(id, sequenceNumber = version + 1, createdAt = at, reason))
            is ReservationStatus.Released -> Ok(null)
            ReservationStatus.Pinned -> Err(ReservationBeingBought(id))
            ReservationStatus.Committed -> Err(ReservationClosed(status))
        }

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
