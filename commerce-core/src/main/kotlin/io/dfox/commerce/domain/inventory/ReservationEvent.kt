package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.inventory.published.ReservationId
import kotlin.time.Instant

/** How far a reservation across several products has got */
sealed interface ReservationEvent : DomainEvent {
    val reservationId: ReservationId
    val sequenceNumber: Int
    val createdAt: Instant
}

/** A reservation's first event, whose sequence number is always 0 */
@ConsistentCopyVisibility
data class ReservationRequested private constructor(
    override val reservationId: ReservationId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val holder: String,
    val lines: List<ReservationLine>,
    val expiresAt: Instant
) : ReservationEvent {
    constructor(
        reservationId: ReservationId,
        createdAt: Instant,
        holder: String,
        lines: List<ReservationLine>,
        expiresAt: Instant
    ) : this(
        reservationId,
        sequenceNumber = 0,
        createdAt,
        holder,
        lines,
        expiresAt
    )
}

/** Every product holds its part */
data class ReservationHeld(
    override val reservationId: ReservationId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
) : ReservationEvent

data class ReservationPinned(
    override val reservationId: ReservationId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
) : ReservationEvent

data class ReservationUnpinned(
    override val reservationId: ReservationId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
) : ReservationEvent

data class ReservationCommitted(
    override val reservationId: ReservationId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
) : ReservationEvent

data class ReservationReleased(
    override val reservationId: ReservationId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reason: ReleaseReason
) : ReservationEvent
