package io.dfox.commerce.infrastructure.inventory

import io.dfox.commerce.infrastructure.avro.ReservationAvro
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedAggregateRepository
import io.dfox.commerce.infrastructure.messaging.StripedLocks
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec
import kotlin.time.Instant

/**
 * Reservations saved as their events in the reservations topic, with each one's current state and
 * its events kept in the store, each event under its own key for the admin's log of it. They're
 * locked optimistically, as the products are. Those that are holding or held are indexed by when
 * they expire, so the sweep reads only those that are due.
 *
 * A holder may only have one open reservation, which no one reservation's lock can promise, so a
 * new reservation also takes its holder's lock, from a set of its own, while it checks the
 * holder's latest reservation and is saved. With one writer, that's enough.
 */
class EventSourcedReservationRepository(
    reservations: AggregateLog<ReservationEvent>,
    store: Store
) : EventSourcedAggregateRepository<ReservationId, ReservationEvent, ReservationRepositoryError>(
    aggregates = reservations,
    store,
    keyOf = ReservationEvent::reservationId,
    mapping = ReservationAvro,
    family = ReservationRepositoryError::class
), ReservationRepository {

    private val holderLocks = StripedLocks()

    override fun newId(holder: String): ReservationId = idWith(holder, ReservationId::random)

    override suspend fun findReservation(id: ReservationId): Reservation? =
        read(id) { store.find(RESERVATIONS, id.toString()) }

    override suspend fun findDue(at: Instant, after: ReservationCursor?, size: Int): Page<Reservation, ReservationCursor> =
        read {
            val members = store.findMembers(UNBOUGHT_BY_EXPIRY, after?.let { memberOf(it) }, size + 1)
            val keys = members.map { IndexMembers.idOf(it).toString() }
            val found = store.findAll(RESERVATIONS, keys)
            val due = keys.asSequence().mapNotNull { found[it] }.takeWhile { it.isExpiredAt(at) }
            Page.of(due, size, ReservationCursor::of)
        }

    override suspend fun findEvents(reservationId: ReservationId, fromSequenceNumber: Int, toSequenceNumber: Int): List<ReservationEvent> =
        read(reservationId) {
            val current = store.find(RESERVATIONS, reservationId.toString())
            if (current == null) {
                emptyList()
            }
            else {
                findEvents(reservationId, fromSequenceNumber.coerceAtLeast(0)..minOf(toSequenceNumber, current.version))
            }
        }

    // A reservation's sequence numbers start at 0, so version n is its first n + 1 events
    override suspend fun findVersion(id: ReservationId, version: Int): Reservation? =
        read(id) {
            val current = store.find(RESERVATIONS, id.toString())
            if (current == null || version !in 0..current.version) null else Reservation.replay(findEvents(id, 0..version))
        }

    override suspend fun save(event: ReservationEvent): Result<Unit, ReservationRepositoryError> =
        saving(event) {
            val reservation = store.find(RESERVATIONS, event.reservationId.toString())
            if (event is ReservationRequested) {
                if (reservation != null) Err(ReservationAlreadyExists(event.reservationId)) else request(event)
            }
            else if (reservation == null) {
                Err(ReservationNotFound(event.reservationId))
            }
            else if (reservation.version != event.sequenceNumber - 1) {
                Err(ReservationVersionConflict(event.reservationId, reservation.version, event.sequenceNumber))
            }
            else {
                record(event)
                Ok(Unit)
            }
        }

    /** Records the reservation, unless another of its holder's is open when this one is asked for */
    private suspend fun request(event: ReservationRequested): Result<Unit, ReservationRepositoryError> =
        holderLocks.withLock(event.holder) {
            val open = store.find(LATEST_BY_HOLDER, event.holder)
                ?.let { id -> store.find(RESERVATIONS, id) }
                ?.takeIf { it.isOpenAt(event.createdAt) }
            if (open != null) {
                Err(ActiveReservationExists(open))
            }
            else {
                record(event)
                Ok(Unit)
            }
        }

    override suspend fun readAhead(events: List<ReservationEvent>, batch: StoreBatch) =
        batch.readAhead(RESERVATIONS, events.filterNot { it is ReservationRequested }.map { it.reservationId.toString() })

    override suspend fun apply(event: ReservationEvent, batch: StoreBatch) {
        val key = event.reservationId.toString()
        val applied = if (event is ReservationRequested) {
            batch.put(LATEST_BY_HOLDER, event.holder, key)
            Reservation.applyRequested(event)
        }
        else {
            val reservation = batch.find(RESERVATIONS, key)
                ?: throw IllegalStateException("${event.reservationId} was changed before it was requested")
            reservation.applyEvent(event)
        }
        batch.put(RESERVATIONS, key, applied)
        batch.put(EVENTS, eventKey(event.reservationId, event.sequenceNumber), event)
        batch.index(
            UNBOUGHT_BY_EXPIRY,
            memberOf(ReservationCursor.of(applied)),
            present = applied.status == ReservationStatus.Holding || applied.status == ReservationStatus.Active
        )
    }

    private suspend fun findEvents(id: ReservationId, sequenceNumbers: IntRange): List<ReservationEvent> {
        val keys = sequenceNumbers.map { eventKey(id, it) }
        val found = store.findAll(EVENTS, keys)
        return keys.map { key -> found[key] ?: throw IllegalStateException("No event $key, though its reservation is past it") }
    }

    companion object {
        val RESERVATIONS = ValueSpec<Reservation>("reservations")
        val EVENTS = ValueSpec<ReservationEvent>("reservation-events")
        val LATEST_BY_HOLDER = ValueSpec<String>("latest-reservation-ids-by-holder")
        const val UNBOUGHT_BY_EXPIRY = "reservations-unbought-by-expiry"

        private fun memberOf(cursor: ReservationCursor) =
            IndexMembers.soonestFirst(cursor.expiresAt, cursor.reservationId.value)

        private fun eventKey(id: ReservationId, sequenceNumber: Int) = "$id/$sequenceNumber"
    }
}
