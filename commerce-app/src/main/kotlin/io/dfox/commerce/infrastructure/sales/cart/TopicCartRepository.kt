package io.dfox.commerce.infrastructure.sales.cart

import io.dfox.commerce.domain.sales.cart.*
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.get
import com.github.michaelbull.result.getError
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryLogTransactions
import io.dfox.commerce.infrastructure.messaging.TopicRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Carts saved as their events in the carts topic, with each cart's events held in memory. A cart is
 * rebuilt from them on top of a snapshot, which is only ever made from saved events.
 */
class TopicCartRepository(
    carts: AggregateLog<CartEvent> = AggregateLog(InMemoryEventLog(TopicSpecs.carts), InMemoryLogTransactions)
) : TopicRepository<CartId, CartEvent>(carts, CartEvent::id), CartRepository {

    private val snapshots = ConcurrentHashMap<CartId, Cart>()
    private val eventsByCart = ConcurrentHashMap<CartId, CopyOnWriteArrayList<CartEvent>>()

    override suspend fun findCart(id: CartId): Cart? =
        read(id) {
            // Read the snapshot first: snapshots are only built from saved events, so
            // the events read here are never behind this snapshot.
            val snapshot = snapshots[id]
            val newEvents = eventsAfter(id, snapshot)
            if (newEvents.isEmpty()) snapshot else replay(snapshot, newEvents)
        }

    // Copy through a Sequence because its single iterator sees a fixed view
    // of the list, whereas List.drop can re-read the list as it grows.
    override suspend fun findEvents(cartId: CartId, fromSequenceNumber: Int): List<CartEvent> =
        read(cartId) { eventsFrom(cartId, fromSequenceNumber) }

    private fun eventsFrom(cartId: CartId, fromSequenceNumber: Int): List<CartEvent> =
        eventsByCart[cartId]
            ?.asSequence()
            ?.drop(fromSequenceNumber)
            ?.toList()
            .orEmpty()

    override suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError> =
        withLock(event.id) {
            val events = eventsByCart[event.id]
            if (event is CartCreated) {
                if (events != null) {
                    Err(CartAlreadyExists(event.id))
                }
                else {
                    record(event)
                    Ok(Unit)
                }
            }
            else if (events == null) {
                Err(CartNotFound(event.id))
            }
            else {
                val version = events.size - 1
                if (version == event.sequenceNumber - 1) {
                    Cart.checkEvent(event)
                    record(event)
                    Ok(Unit)
                }
                else {
                    Err(CartVersionConflict(event.id, version, event.sequenceNumber))
                }
            }
        }

    override fun apply(event: CartEvent) {
        eventsByCart.computeIfAbsent(event.id) { CopyOnWriteArrayList() }.add(event)
    }

    override fun forget(key: CartId) {
        val _ = eventsByCart.remove(key)
        val _ = snapshots.remove(key)
    }

    override suspend fun updateSnapshots(): SnapshotUpdates {
        val results = read { eventsByCart.keys.toList() }.associateWith { id -> buildUpdatedSnapshot(id) }

        val updates = results.mapNotNull { (id, result) -> result.get()?.let { id to it } }
        val failures = results.mapNotNull { (id, result) -> result.getError()?.let { id to it } }

        snapshots.putAll(updates)
        return SnapshotUpdates(updates.size, failures.toMap())
    }

    /** The cart's new snapshot, or null if its current one is up to date */
    private fun buildUpdatedSnapshot(id: CartId): Result<Cart?, Exception> =
        try {
            val snapshot = snapshots[id]
            Ok(
                eventsAfter(id, snapshot)
                    .takeIf { it.isNotEmpty() }
                    ?.let { newEvents -> replay(snapshot, newEvents) }
            )
        } catch (e: Exception) {
            Err(e)
        }

    private fun eventsAfter(id: CartId, snapshot: Cart?): List<CartEvent> =
        eventsFrom(id, if (snapshot == null) 0 else snapshot.version + 1)

    private fun replay(snapshot: Cart?, newEvents: List<CartEvent>): Cart =
        if (snapshot == null) {
            val createEvent = newEvents[0] as CartCreated
            newEvents
                .drop(1)
                .fold(Cart.applyCreate(createEvent)) { cart, event ->
                    cart.applyEvent(event)
                }
        }
        else {
            newEvents.fold(snapshot) { cart, event ->
                cart.applyEvent(event)
            }
        }
}
