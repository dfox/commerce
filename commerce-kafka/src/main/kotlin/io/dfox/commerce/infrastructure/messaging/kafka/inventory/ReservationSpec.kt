package io.dfox.commerce.infrastructure.messaging.kafka.inventory

import io.dfox.commerce.domain.inventory.ActiveReservationExists
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationCursor
import io.dfox.commerce.domain.inventory.ReservationEvent
import io.dfox.commerce.domain.inventory.ReservationRequested
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.infrastructure.avro.ReservationAvro
import io.dfox.commerce.infrastructure.avro.StoredReservationAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.AggregateSpec
import io.dfox.commerce.infrastructure.messaging.kafka.StateKeys

/**
 * Reservations as commands, listed by when they expire while they're holding or held, so the sweep
 * reads only those due. A holder may only have one open reservation, which no one reservation can
 * check, so a holder's reservations share a partition, and its task notes the latest of each
 * holder's, and refuses a new one while that one is open.
 */
internal object ReservationSpec {
    private const val UNBOUGHT_BY_EXPIRY = "unbought-by-expiry"

    /** The note naming [holder]'s latest reservation */
    private fun latestOf(holder: String) = "latest/$holder"

    /**
     * Finds a reservation's place among those holding or held, by when it expires.
     *
     * @param cursor where the reservation is in the list
     * @return its place
     */
    fun unboughtPlaceOf(cursor: ReservationCursor): String = StateKeys.soonestFirst(UNBOUGHT_BY_EXPIRY, cursor.expiresAt, cursor.reservationId.toString())

    /** Below every reservation holding or held */
    val firstUnbought = StateKeys.firstOf(UNBOUGHT_BY_EXPIRY)
    /** Above every reservation holding or held */
    val lastUnbought = StateKeys.lastOf(UNBOUGHT_BY_EXPIRY)

    /** How reservations are saved */
    val spec = AggregateSpec<ReservationEvent, Reservation>(
        name = TopicSpecs.reservations.name,
        events = ReservationAvro,
        state = StoredReservationAvro,
        keyOf = { event -> event.reservationId.toString() },
        sequenceNumberOf = ReservationEvent::sequenceNumber,
        creates = { event -> event is ReservationRequested },
        versionOf = Reservation::version,
        apply = { current, event ->
            if (event is ReservationRequested) {
                Reservation.Companion.applyRequested(event)
            }
            else {
                checkNotNull(current) { "${event.reservationId} was changed before it was requested" }.applyEvent(event)
            }
        },
        indexesOf = { reservation ->
            when (reservation.status) {
                ReservationStatus.Holding, ReservationStatus.Active -> listOf(
                    unboughtPlaceOf(
                        ReservationCursor.Companion.of(
                            reservation
                        )
                    )
                )

                else -> emptyList()
            }
        },
        refusalOf = { event, held ->
            if (event is ReservationRequested) {
                held.note(latestOf(event.holder))
                    ?.let(held::aggregate)
                    ?.takeIf { it.isOpenAt(event.createdAt) }
                    ?.let(::ActiveReservationExists)
            }
            else {
                null
            }
        },
        notesOf = { event -> if (event is ReservationRequested) mapOf(latestOf(event.holder) to event.reservationId.toString()) else emptyMap() }
    )
}