package io.dfox.commerce.domain

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.get
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.onOk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.uuid.Uuid

class InMemoryCartRepository : CartRepository {

    private val snapshots = ConcurrentHashMap<Uuid, Cart>()
    private val eventsByCart = ConcurrentHashMap<Uuid, CopyOnWriteArrayList<CartEvent>>()

    // Dropping the oldest events means tryEmit never fails, and a slow subscriber
    // misses events rather than holding up a save
    private val _events = MutableSharedFlow<CartEvent>(
        replay = CartRepository.EVENT_REPLAY_SIZE,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    override val events: SharedFlow<CartEvent> = _events.asSharedFlow()

    override suspend fun findCart(id: Uuid): Cart? {
        // Read the snapshot first: snapshots are only built from saved events, so
        // the events read here are never behind this snapshot.

        val snapshot = snapshots[id]
        val newEvents = findEventsAfter(id, snapshot)
        return if (newEvents.isEmpty()) snapshot else replay(snapshot, newEvents)
    }

    // Copy through a Sequence because its single iterator sees a fixed view
    // of the list, whereas List.drop can re-read the list as it grows.
    override suspend fun findEvents(cartId: Uuid, fromSequenceNumber: Int): List<CartEvent> =
        eventsByCart[cartId]
            ?.asSequence()
            ?.drop(fromSequenceNumber)
            ?.toList()
            .orEmpty()

    override suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError> {
        var result: Result<Unit, CartRepositoryError> = Ok(Unit)

        eventsByCart.compute(event.id) { _, entityEvents ->
            if (event is CartCreated) {
                if (entityEvents != null) {
                    result = Err(CartAlreadyExists(event.id))
                    entityEvents
                }
                else {
                    val newEvents = CopyOnWriteArrayList<CartEvent>()
                    newEvents.add(event)
                    newEvents
                }
            }
            else if (entityEvents == null) {
                result = Err(CartNotFound(event.id))
                null
            }
            else {
                val version = entityEvents.size - 1
                if (version == event.sequenceNumber - 1) {
                    Cart.checkEvent(event)
                    entityEvents.add(event)
                }
                else {
                    result = Err(
                        CartVersionConflict(event.id, version, event.sequenceNumber)
                    )
                }
                entityEvents
            }
        }

        // Emit outside compute so that subscribers never run while holding the map's lock
        return result.onOk {
            _events.tryEmit(event)
        }
    }

    override suspend fun updateSnapshots(): SnapshotUpdates {
        val results = eventsByCart.keys.associateWith { id -> buildUpdatedSnapshot(id) }

        val updates = results.mapNotNull { (id, result) -> result.get()?.let { id to it } }
        val failures = results.mapNotNull { (id, result) -> result.getError()?.let { id to it } }

        snapshots.putAll(updates)
        return SnapshotUpdates(updates.size, failures.toMap())
    }

    /** The cart's new snapshot, or null if its current one is up to date */
    private suspend fun buildUpdatedSnapshot(id: Uuid): Result<Cart?, Exception> =
        try {
            val snapshot = snapshots[id]
            Ok(
                findEventsAfter(id, snapshot)
                    .takeIf { it.isNotEmpty() }
                    ?.let { newEvents -> replay(snapshot, newEvents) }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Err(e)
        }

    private suspend fun findEventsAfter(id: Uuid, snapshot: Cart?): List<CartEvent> =
        findEvents(id, if (snapshot == null) 0 else snapshot.version + 1)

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
