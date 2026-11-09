package io.dfox.commerce.infrastructure.inventory

import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.domain.inventory.published.*
import io.dfox.commerce.infrastructure.messaging.InMemoryOutbox
import io.dfox.commerce.infrastructure.messaging.Outbox
import io.dfox.commerce.service.eventFlow
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.combine
import com.github.michaelbull.result.map
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Instant

/** What other contexts should hear of a change goes to inventory's [outbox], under the same lock */
class InMemoryInventoryRepository(
    private val outbox: Outbox<InventoryIntegrationEvent> = InMemoryOutbox("inventory")
) : InventoryRepository {

    // Guards all of the state below, which makes a change to several products atomic
    private val mutex = Mutex()
    private val items = HashMap<ProductId, InventoryItem>()
    private val eventsByProduct = HashMap<ProductId, MutableList<InventoryEvent>>()
    private val reservations = HashMap<ReservationId, Reservation>()
    // A pinned reservation is being bought, so it doesn't stop its holder reserving again
    private val activeReservationIdsByHolder = HashMap<String, ReservationId>()

    private val _events = eventFlow<InventoryEvent>()

    override val events: SharedFlow<InventoryEvent> = _events.asSharedFlow()

    override suspend fun findItem(productId: ProductId): InventoryItem? =
        mutex.withLock { items[productId] }

    override suspend fun findAvailability(productIds: Set<ProductId>, at: Instant): Map<ProductId, Int> =
        findStock(productIds, at).mapValues { (_, stock) -> stock.available }

    override suspend fun findStock(productIds: Set<ProductId>, at: Instant): Map<ProductId, StockLevel> =
        mutex.withLock {
            val expiredLines = findDueReservations(at).flatMap { it.lines }

            productIds.associateWith { id ->
                val expired = expiredLines.filter { it.productId == id }.sumOf { it.quantity }
                val item = items[id] ?: InventoryItem.create(id)
                StockLevel(item.onHand, item.reserved - expired)
            }
        }

    override suspend fun findEvents(
        productId: ProductId,
        fromSequenceNumber: Int
    ): List<InventoryEvent> =
        mutex.withLock {
            eventsByProduct[productId]
                ?.filter { it.sequenceNumber >= fromSequenceNumber }
                .orEmpty()
        }

    override suspend fun findReservation(id: ReservationId): Reservation? =
        mutex.withLock { reservations[id] }

    override suspend fun receive(
        productId: ProductId,
        quantity: Int,
        at: Instant
    ): Result<Unit, InventoryError> =
        change {
            (items[productId] ?: InventoryItem.create(productId))
                .receive(quantity, at)
                .map { event -> append(productId) { event } }
        }

    override suspend fun returnStock(
        restockId: RestockId,
        quantities: Map<ProductId, Int>,
        at: Instant
    ): Result<Unit, InventoryError> =
        change {
            // Every product decides before any is changed, so a refusal leaves them all as they were
            quantities
                .map { (productId, quantity) ->
                    (items[productId] ?: InventoryItem.create(productId)).returnStock(quantity, restockId, at)
                }
                .combine()
                .map { events ->
                    events.forEach { event -> append(event.productId) { event } }
                    // Once for the whole restock, however many products it had
                    outbox.append(StockRestocked(restockId))
                }
        }

    override suspend fun remove(
        productId: ProductId,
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

            val existing = findOpenReservation(reservation.holder)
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
                            productId = line.productId,
                            sequenceNumber = item.version + 1,
                            createdAt = at,
                            quantity = line.quantity,
                            reservationId = reservation.id
                        )
                    }
                }
                reservations[reservation.id] = reservation
                activeReservationIdsByHolder[reservation.holder] = reservation.id
                Ok(reservation)
            }
        }

    override suspend fun pin(
        id: ReservationId,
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
                        val _ = activeReservationIdsByHolder.remove(reservation.holder, reservation.id)
                        Ok(updateStatus(reservation, ReservationStatus.Pinned))
                    }
                ReservationStatus.Pinned -> Err(ReservationPinned(id))
                ReservationStatus.Committed, is ReservationStatus.Released ->
                    Err(ReservationClosed(reservation.status))
            }
        }

    override suspend fun unpin(id: ReservationId): Result<Reservation, InventoryError> =
        change {
            val reservation = reservations[id]
            when (reservation?.status) {
                null -> Err(ReservationNotFound(id))
                ReservationStatus.Active ->
                    throw IllegalStateException("Reservation isn't pinned: $id")
                ReservationStatus.Pinned -> {
                    // Its holder was still being served by it, so it can't have reserved again
                    if (activeReservationIdsByHolder.putIfAbsent(reservation.holder, reservation.id) != null) {
                        throw IllegalStateException("Holder ${reservation.holder} reserved again while $id was pinned")
                    }
                    Ok(updateStatus(reservation, ReservationStatus.Active))
                }
                ReservationStatus.Committed, is ReservationStatus.Released ->
                    Err(ReservationClosed(reservation.status))
            }
        }

    override suspend fun commit(id: ReservationId, at: Instant): Result<Reservation, InventoryError> =
        change {
            val reservation = reservations[id]
            when (reservation?.status) {
                null -> Err(ReservationNotFound(id))
                ReservationStatus.Active ->
                    throw IllegalStateException("Reservation isn't pinned: $id")
                ReservationStatus.Pinned -> {
                    reservation.lines.forEach { line ->
                        append(line.productId) { item ->
                            StockCommitted(
                                productId = line.productId,
                                sequenceNumber = item.version + 1,
                                createdAt = at,
                                quantity = line.quantity,
                                reservationId = id
                            )
                        }
                    }
                    activeReservationIdsByHolder.remove(reservation.holder, reservation.id)
                    Ok(updateStatus(reservation, ReservationStatus.Committed))
                }
                ReservationStatus.Committed -> Ok(reservation)
                is ReservationStatus.Released -> Err(ReservationClosed(reservation.status))
            }
        }

    override suspend fun release(
        id: ReservationId,
        at: Instant
    ): Result<Reservation, InventoryError> =
        change {
            val reservation = reservations[id]
            when (reservation?.status) {
                null -> Err(ReservationNotFound(id))
                ReservationStatus.Active -> Ok(applyRelease(reservation, ReleaseReason.REQUESTED, at))
                ReservationStatus.Pinned -> Err(ReservationPinned(id))
                ReservationStatus.Committed -> Err(ReservationClosed(reservation.status))
                is ReservationStatus.Released -> Ok(reservation)
            }
        }

    override suspend fun expireReservations(at: Instant): Int =
        change { expireDueReservations(at) }

    /**
     * Runs a change under the lock, then emits its events. A block only throws for a bug, and
     * whatever it wrote before throwing stays written, which a database transaction would undo.
     */
    private suspend fun <T> change(block: Change.() -> T): T {
        val change = Change()
        val result = mutex.withLock { change.block() }

        // Emit outside the lock so that subscribers never run while holding it
        change.newEvents.forEach { event ->
            val _ = _events.tryEmit(event)
        }
        return result
    }

    private fun findOpenReservation(holder: String): Reservation? =
        activeReservationIdsByHolder[holder]?.let { reservations[it] }

    private fun findDueReservations(at: Instant): List<Reservation> =
        activeReservationIdsByHolder.values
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

        fun append(productId: ProductId, createEvent: (InventoryItem) -> InventoryEvent) {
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
                        productId = line.productId,
                        sequenceNumber = item.version + 1,
                        createdAt = at,
                        quantity = line.quantity,
                        reservationId = reservation.id,
                        reason
                    )
                }
            }
            activeReservationIdsByHolder.remove(reservation.holder, reservation.id)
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
