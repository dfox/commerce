package io.dfox.commerce.infrastructure.inventory

import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.service.eventFlow
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Instant
import kotlin.uuid.Uuid

class InMemoryInventoryRepository : InventoryRepository {

    // Guards all of the state below, which makes a change to several products atomic
    private val mutex = Mutex()
    private val items = HashMap<Uuid, InventoryItem>()
    private val eventsByProduct = HashMap<Uuid, MutableList<InventoryEvent>>()
    private val reservations = HashMap<Uuid, Reservation>()
    private val openReservationIdsByCart = HashMap<Uuid, Uuid>()

    private val _events = eventFlow<InventoryEvent>()

    override val events: SharedFlow<InventoryEvent> = _events.asSharedFlow()

    override suspend fun findItem(productId: Uuid): InventoryItem? =
        mutex.withLock { items[productId] }

    override suspend fun findAvailability(productIds: Set<Uuid>, at: Instant): Map<Uuid, Int> =
        findStock(productIds, at).mapValues { (_, stock) -> stock.available }

    override suspend fun findStock(productIds: Set<Uuid>, at: Instant): Map<Uuid, StockLevel> =
        mutex.withLock {
            val expiredLines = findDueReservations(at).flatMap { it.lines }

            productIds.associateWith { id ->
                val expired = expiredLines.filter { it.productId == id }.sumOf { it.quantity }
                val item = items[id] ?: InventoryItem.create(id)
                StockLevel(item.onHand, item.reserved - expired)
            }
        }

    override suspend fun findEvents(
        productId: Uuid,
        fromSequenceNumber: Int
    ): List<InventoryEvent> =
        mutex.withLock {
            eventsByProduct[productId]
                ?.filter { it.sequenceNumber >= fromSequenceNumber }
                .orEmpty()
        }

    override suspend fun findReservation(id: Uuid): Reservation? =
        mutex.withLock { reservations[id] }

    override suspend fun findActiveReservation(cartId: Uuid, now: Instant): Reservation? =
        mutex.withLock {
            findOpenReservation(cartId)?.takeUnless { it.isExpiredAt(now) }
        }

    override suspend fun receive(
        productId: Uuid,
        quantity: Int,
        at: Instant
    ): Result<Unit, InventoryError> =
        change {
            (items[productId] ?: InventoryItem.create(productId))
                .receive(quantity, at)
                .map { event -> append(productId) { event } }
        }

    override suspend fun remove(
        productId: Uuid,
        quantity: Int,
        at: Instant
    ): Result<Unit, InventoryError> =
        change {
            val _ = expireDueReservations(at)

            (items[productId] ?: InventoryItem.create(productId))
                .remove(quantity, at)
                .map { event -> append(productId) { event } }
        }

    override suspend fun reserve(
        reservation: Reservation,
        at: Instant
    ): Result<Reservation, InventoryError> =
        change {
            if (reservation.status != ReservationStatus.Active) {
                throw IllegalStateException("Reservation isn't active: ${reservation.id}")
            }
            if (reservation.id in reservations) {
                throw IllegalStateException("Reservation already exists: ${reservation.id}")
            }

            val _ = expireDueReservations(at)

            val existing = findOpenReservation(reservation.cartId)
            val shortages = findShortages(reservation)
            if (existing != null) {
                Err(ActiveReservationExists(existing))
            }
            else if (shortages.isNotEmpty()) {
                Err(InsufficientStock(shortages))
            }
            else {
                reservation.lines.forEach { line ->
                    append(line.productId) { item ->
                        StockReserved(
                            line.productId,
                            item.version + 1,
                            at,
                            line.quantity,
                            reservation.id
                        )
                    }
                }
                reservations[reservation.id] = reservation
                openReservationIdsByCart[reservation.cartId] = reservation.id
                Ok(reservation)
            }
        }

    override suspend fun beginCompletion(
        id: Uuid,
        at: Instant
    ): Result<Reservation, InventoryError> =
        change {
            val reservation = reservations[id]
            when (reservation?.status) {
                null -> Err(ReservationNotFound(id))
                ReservationStatus.Active ->
                    if (reservation.isExpiredAt(at)) {
                        Err(ReservationClosed(applyRelease(reservation, ReleaseReason.EXPIRED, at).status))
                    }
                    else {
                        Ok(updateStatus(reservation, ReservationStatus.Completing))
                    }
                ReservationStatus.Completing -> Err(ReservationInProgress(id))
                ReservationStatus.Committed, is ReservationStatus.Released ->
                    Err(ReservationClosed(reservation.status))
            }
        }

    override suspend fun abandonCompletion(id: Uuid): Result<Reservation, InventoryError> =
        change {
            val reservation = reservations[id]
            when (reservation?.status) {
                null -> Err(ReservationNotFound(id))
                ReservationStatus.Active ->
                    throw IllegalStateException("Reservation isn't completing: $id")
                ReservationStatus.Completing -> Ok(updateStatus(reservation, ReservationStatus.Active))
                ReservationStatus.Committed, is ReservationStatus.Released ->
                    Err(ReservationClosed(reservation.status))
            }
        }

    override suspend fun commit(id: Uuid, at: Instant): Result<Reservation, InventoryError> =
        change {
            val reservation = reservations[id]
            when (reservation?.status) {
                null -> Err(ReservationNotFound(id))
                ReservationStatus.Active ->
                    throw IllegalStateException("Reservation isn't completing: $id")
                ReservationStatus.Completing -> {
                    reservation.lines.forEach { line ->
                        append(line.productId) { item ->
                            StockCommitted(line.productId, item.version + 1, at, line.quantity, id)
                        }
                    }
                    openReservationIdsByCart.remove(reservation.cartId)
                    Ok(updateStatus(reservation, ReservationStatus.Committed))
                }
                ReservationStatus.Committed -> Ok(reservation)
                is ReservationStatus.Released -> Err(ReservationClosed(reservation.status))
            }
        }

    override suspend fun release(
        id: Uuid,
        reason: ReleaseReason,
        at: Instant
    ): Result<Reservation, InventoryError> =
        change {
            val reservation = reservations[id]
            when (reservation?.status) {
                null -> Err(ReservationNotFound(id))
                ReservationStatus.Active -> Ok(applyRelease(reservation, reason, at))
                ReservationStatus.Completing ->
                    if (reason == ReleaseReason.CART_CHANGED) {
                        Ok(applyRelease(reservation, reason, at))
                    }
                    else {
                        Err(ReservationInProgress(id))
                    }
                ReservationStatus.Committed -> Err(ReservationClosed(reservation.status))
                is ReservationStatus.Released -> Ok(reservation)
            }
        }

    override suspend fun expireReservations(at: Instant): Int =
        change { expireDueReservations(at) }

    /** Runs a change under the lock, then emits its events. */
    private suspend fun <T> change(block: Change.() -> T): T {
        val change = Change()
        val result = mutex.withLock { change.block() }

        // Emit outside the lock so that subscribers never run while holding it
        change.newEvents.forEach { event ->
            val _ = _events.tryEmit(event)
        }
        return result
    }

    private fun findOpenReservation(cartId: Uuid): Reservation? =
        openReservationIdsByCart[cartId]?.let { reservations[it] }

    private fun findDueReservations(at: Instant): List<Reservation> =
        openReservationIdsByCart.values
            .mapNotNull { reservations[it] }
            .filter { it.isExpiredAt(at) }

    private fun findShortages(reservation: Reservation): List<StockShortage> =
        reservation.lines.mapNotNull { line ->
            val available = items[line.productId]?.available ?: 0
            if (line.quantity > available) {
                StockShortage(line.productId, line.quantity, available)
            }
            else {
                null
            }
        }

    /** The events produced by one change. Its methods must only run while holding the lock. */
    private inner class Change {
        val newEvents = mutableListOf<InventoryEvent>()

        fun append(productId: Uuid, createEvent: (InventoryItem) -> InventoryEvent) {
            val item = items[productId] ?: InventoryItem.create(productId)
            val event = createEvent(item)

            // Apply first because this is what rejects an invalid event
            items[productId] = item.applyEvent(event)
            eventsByProduct.getOrPut(productId) { mutableListOf() }.add(event)
            newEvents.add(event)
        }

        fun applyRelease(
            reservation: Reservation,
            reason: ReleaseReason,
            at: Instant
        ): Reservation {
            reservation.lines.forEach { line ->
                append(line.productId) { item ->
                    StockReleased(
                        line.productId,
                        item.version + 1,
                        at,
                        line.quantity,
                        reservation.id,
                        reason
                    )
                }
            }
            openReservationIdsByCart.remove(reservation.cartId)
            return updateStatus(reservation, ReservationStatus.Released(reason))
        }

        fun expireDueReservations(at: Instant): Int {
            val due = findDueReservations(at)
            due.forEach { reservation ->
                val _ = applyRelease(reservation, ReleaseReason.EXPIRED, at)
            }
            return due.size
        }

        fun updateStatus(reservation: Reservation, status: ReservationStatus): Reservation {
            val updated = reservation.copy(status = status)
            reservations[reservation.id] = updated
            return updated
        }
    }
}
