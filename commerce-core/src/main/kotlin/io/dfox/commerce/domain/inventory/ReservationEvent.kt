package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.inventory.published.ReservationId
import kotlin.time.Instant

/** How far a reservation across several products has got */
sealed interface ReservationEvent : DomainEvent {
    /** The reservation it happened to */
    val reservationId: ReservationId

    /** Where it comes in the reservation's events, starting at 0 for its request */
    val sequenceNumber: Int

    /** When it happened */
    val createdAt: Instant
}

/**
 * A reservation was asked for. Each product then holds its part.
 *
 * @property holder whoever holds it, such as a cart's ID
 * @property lines what to hold
 * @property expiresAt when the holds run out
 */
@ConsistentCopyVisibility
data class ReservationRequested private constructor(
    override val reservationId: ReservationId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val holder: String,
    val lines: List<ReservationLine>,
    val expiresAt: Instant
) : ReservationEvent {
    /**
     * Makes the event, which is always a reservation's first.
     *
     * @param reservationId the new reservation's ID
     * @param createdAt when it was asked for
     * @param holder whoever holds it
     * @param lines what to hold
     * @param expiresAt when the holds run out
     */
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

/** Every product holds its part, so the reservation is complete */
data class ReservationHeld(
    override val reservationId: ReservationId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
) : ReservationEvent

/** The reservation stops expiring, because its holder is buying it */
data class ReservationPinned(
    override val reservationId: ReservationId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
) : ReservationEvent

/** The reservation can expire again, such as after a payment that didn't go through */
data class ReservationUnpinned(
    override val reservationId: ReservationId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
) : ReservationEvent

/** The reservation's stock was sold */
data class ReservationCommitted(
    override val reservationId: ReservationId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
) : ReservationEvent

/**
 * The reservation's stock was given back.
 *
 * @property reason why
 */
data class ReservationReleased(
    override val reservationId: ReservationId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reason: ReleaseReason
) : ReservationEvent
