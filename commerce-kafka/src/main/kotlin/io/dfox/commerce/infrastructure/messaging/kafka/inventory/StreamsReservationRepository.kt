package io.dfox.commerce.infrastructure.messaging.kafka.inventory

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationAlreadyExists
import io.dfox.commerce.domain.inventory.ReservationCursor
import io.dfox.commerce.domain.inventory.ReservationEvent
import io.dfox.commerce.domain.inventory.ReservationNotFound
import io.dfox.commerce.domain.inventory.ReservationRepository
import io.dfox.commerce.domain.inventory.ReservationRepositoryError
import io.dfox.commerce.domain.inventory.ReservationVersionConflict
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.infrastructure.messaging.kafka.CommandReply
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.ReservationSpec
import io.dfox.commerce.infrastructure.messaging.kafka.StateKeys
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import kotlin.time.Instant

/**
 * Reservations saved through Kafka Streams. The task that owns a reservation's partition checks
 * its version, and since a holder's reservations share a partition, that one task also checks
 * that the holder has no other open. Reads come from this node's copy of every reservation.
 *
 * @param aggregates the aggregates' topology, which runs the saves and holds this node's copy
 */
class StreamsReservationRepository(private val aggregates: StreamsAggregates) : ReservationRepository {

    private val spec = ReservationSpec.spec

    /** Makes an ID in [holder]'s partition, so one task sees every reservation the holder has */
    override fun newId(holder: String): ReservationId = aggregates.idWith(holder, ReservationId.Companion::random)

    /** Reads the reservation from this node's copy */
    override suspend fun findReservation(id: ReservationId): Reservation? = aggregates.find(spec, id.toString())

    /** Reads the list of those holding or held, by when they expire, up to the first not yet due */
    override suspend fun findDue(at: Instant, after: ReservationCursor?, size: Int): Page<Reservation, ReservationCursor> {
        // Just past the cursor's place, since a range includes both ends
        val from = after?.let { cursor -> StateKeys.indexOf(ReservationSpec.unboughtPlaceOf(cursor)) + "\u0000" } ?: ReservationSpec.firstUnbought
        val reservations = aggregates.findBetween(spec, from, ReservationSpec.lastUnbought, size + 1)
        return Page.Companion.of(reservations.asSequence().takeWhile { it.isExpiredAt(at) }, size, ReservationCursor.Companion::of)
    }

    /**
     * Proposes the event as a command, which the task that owns the reservation's partition checks
     * and saves, along with the holder having no other open.
     */
    override suspend fun save(event: ReservationEvent): Result<Unit, ReservationRepositoryError> =
        when (val reply = aggregates.propose(spec, event)) {
            CommandReply.Accepted -> Ok(Unit)
            // A removed one's ID was used, just as one that exists
            CommandReply.AlreadyExists, CommandReply.Removed -> Err(ReservationAlreadyExists(event.reservationId))
            CommandReply.NotFound -> Err(ReservationNotFound(event.reservationId))
            is CommandReply.Conflict -> Err(
                ReservationVersionConflict(
                    event.reservationId,
                    reply.current,
                    event.sequenceNumber
                )
            )
            is CommandReply.Rejected ->
                Err(
                    reply.error as? ReservationRepositoryError
                        ?: throw IllegalStateException("A reservation was refused with ${reply.error}")
                )
            is CommandReply.Duplicate -> throw IllegalStateException("A reservation claims no unique keys, but ${reply.key} was taken")
            is CommandReply.Refused -> throw IllegalStateException("A reservation refused its own event: ${reply.reason}")
            is CommandReply.Handled, is CommandReply.Answered -> throw IllegalStateException("A reservation is saved as events it proposes, but got $reply")
        }
}