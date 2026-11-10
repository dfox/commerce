package io.dfox.commerce.infrastructure.inventory

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryLogTransactions
import io.dfox.commerce.infrastructure.messaging.TopicRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap
import kotlin.time.Instant

/**
 * Reservations saved as their events in the reservations topic, with each one's current state
 * held in memory, and locked optimistically, as the products are. Those that are holding or held
 * are indexed by when they expire, so the sweep reads only those that are due.
 *
 * A holder may only have one open reservation, which no one reservation's lock can promise, so a
 * new reservation claims its holder before it's saved, and gives the claim back if that fails.
 * With one writer, that's enough.
 */
class TopicReservationRepository(
    reservations: AggregateLog<ReservationEvent> =
        AggregateLog(InMemoryEventLog(TopicSpecs.reservations), InMemoryLogTransactions)
) : TopicRepository<ReservationId, ReservationEvent>(reservations, ReservationEvent::reservationId), ReservationRepository {

    private val reservationsById = ConcurrentHashMap<ReservationId, Reservation>()

    private val unboughtByExpiry = ConcurrentSkipListMap<ReservationCursor, ReservationId>()

    // Each holder's latest reservation, as it was requested. One that isn't saved yet still counts
    // as open, so that two requests for the same holder can't both get through.
    private val latestByHolder = ConcurrentHashMap<String, Reservation>()

    override suspend fun findReservation(id: ReservationId): Reservation? = read(id) { reservationsById[id] }

    override suspend fun findDue(at: Instant, after: ReservationCursor?, size: Int): Page<Reservation, ReservationCursor> =
        read {
            val unbought = if (after == null) unboughtByExpiry.entries else unboughtByExpiry.tailMap(after, false).entries
            val due = unbought.asSequence()
                .takeWhile { (place, _) -> place.expiresAt <= at }
                .mapNotNull { (_, id) -> reservationsById[id]?.takeIf { it.isExpiredAt(at) } }
            Page.of(due, size, ReservationCursor::of)
        }

    override suspend fun save(event: ReservationEvent): Result<Unit, ReservationRepositoryError> =
        withLock(event.reservationId) {
            val reservation = reservationsById[event.reservationId]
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

    /** Claims the holder, unless another of its reservations is open when this one is asked for */
    private suspend fun request(event: ReservationRequested): Result<Unit, ReservationRepositoryError> {
        val claim = Reservation.applyRequested(event)
        var open: Reservation? = null
        val _ = latestByHolder.compute(event.holder) { _, claimed ->
            val latest = claimed?.let { reservationsById[it.id] ?: it }
            if (latest != null && latest.isOpenAt(event.createdAt)) {
                open = latest
                claimed
            }
            else {
                claim
            }
        }
        open?.let { return Err(ActiveReservationExists(it)) }
        try {
            record(event)
        } catch (e: Exception) {
            // If the topic did take it, reading the reservation again claims the holder again
            val _ = latestByHolder.remove(event.holder, claim)
            throw e
        }
        return Ok(Unit)
    }

    override fun apply(event: ReservationEvent) {
        val applied = if (event is ReservationRequested) {
            Reservation.applyRequested(event).also { requested -> latestByHolder[event.holder] = requested }
        }
        else {
            val reservation = reservationsById[event.reservationId]
                ?: throw IllegalStateException("${event.reservationId} was changed before it was requested")
            reservation.applyEvent(event)
        }
        reservationsById[applied.id] = applied
        if (applied.status == ReservationStatus.Holding || applied.status == ReservationStatus.Active) {
            val _ = unboughtByExpiry.put(ReservationCursor.of(applied), applied.id)
        }
        else {
            val _ = unboughtByExpiry.remove(ReservationCursor.of(applied))
        }
    }

    override fun forget(key: ReservationId) {
        reservationsById.remove(key)?.let { reservation -> val _ = unboughtByExpiry.remove(ReservationCursor.of(reservation)) }
        val _ = latestByHolder.values.removeIf { it.id == key }
    }
}
