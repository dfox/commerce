package io.dfox.commerce.infrastructure.inventory

import io.dfox.commerce.infrastructure.avro.ReservationAvro
import io.dfox.commerce.infrastructure.cluster.NodeAnswer
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryLogTransactions
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedRepository
import io.dfox.commerce.infrastructure.messaging.StripedLocks
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec
import kotlin.time.Instant

/**
 * Reservations saved as their events in the reservations topic, with each one's current state
 * kept in the store, and locked optimistically, as the products are. Those that are holding or held
 * are indexed by when they expire, so the sweep reads only those that are due.
 *
 * A holder may only have one open reservation, which no one reservation's lock can promise, so a
 * new reservation also takes its holder's lock, from a set of its own, while it checks the
 * holder's latest reservation and is saved. With one writer, that's enough.
 */
class EventSourcedReservationRepository(
    reservations: AggregateLog<ReservationEvent> =
        AggregateLog(InMemoryEventLog(TopicSpecs.reservations), InMemoryLogTransactions),
    store: Store = InMemoryStore()
) : EventSourcedRepository<ReservationId, ReservationEvent>(reservations, store, ReservationEvent::reservationId), ReservationRepository {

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

    override suspend fun save(event: ReservationEvent): Result<Unit, ReservationRepositoryError> =
        saveAtOwner(event, ReservationAvro, ReservationRepositoryError::class) { saveHere(event) }

    override val requests: Map<String, suspend (ByteArray) -> NodeAnswer>
        get() = super.requests + saveRequest(ReservationAvro) { event -> saveHere(event) }

    /** Saves [event] on this node, which owns its stream */
    private suspend fun saveHere(event: ReservationEvent): Result<Unit, ReservationRepositoryError> =
        withLock(event.reservationId) {
            val reservation = store.find(RESERVATIONS, event.reservationId.toString())
            if (event is ReservationRequested) {
                if (reservation != null) Err(ReservationAlreadyExists(event.reservationId)) else request(event)
            }
            else if (reservation == null) {
                Err(ReservationNotFound(event.reservationId))
            }
            else if (reservation.version != event.sequenceNumber - 1) {
                Err(ReservationVersionConflict(event.reservationId, expected = event.sequenceNumber - 1, actual = reservation.version))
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
        batch.index(
            UNBOUGHT_BY_EXPIRY,
            memberOf(ReservationCursor.of(applied)),
            present = applied.status == ReservationStatus.Holding || applied.status == ReservationStatus.Active
        )
    }

    companion object {
        val RESERVATIONS = ValueSpec<Reservation>("reservations")
        val LATEST_BY_HOLDER = ValueSpec<String>("latest-reservation-ids-by-holder")
        const val UNBOUGHT_BY_EXPIRY = "reservations-unbought-by-expiry"

        private fun memberOf(cursor: ReservationCursor) =
            IndexMembers.soonestFirst(cursor.expiresAt, cursor.reservationId.value)
    }
}
