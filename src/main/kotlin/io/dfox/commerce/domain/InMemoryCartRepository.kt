package io.dfox.commerce.domain

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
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
        // Read the snapshot first: save appends events before publishing the
        // snapshot, so the events read here are never behind this snapshot.
        // Replay through a Sequence because its single iterator sees a fixed view
        // of the list, whereas List.drop can re-read the list as it grows.

        val snapshot = snapshots[id]
        val entityEvents = eventsByCart[id]
        return if (entityEvents == null) {
            null
        }
        else if (snapshot == null) {
            replay(entityEvents)
        }
        else {
            entityEvents
                .asSequence()
                .drop(snapshot.version + 1)
                .fold(snapshot) { cart, event ->
                    cart.applyEvent(event)
                }
        }
    }

    override suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError> {
        var result: Result<Unit, CartRepositoryError> = Ok(Unit)

        snapshots.compute(event.id) { _, snapshot ->
            if (event is CartCreated) {
                if (snapshot != null) {
                    result = Err(CartAlreadyExists(event.id))
                    snapshot
                }
                else {
                    val newEvents = CopyOnWriteArrayList<CartEvent>()
                    newEvents.add(event)
                    eventsByCart[event.id] = newEvents
                    Cart.applyCreate(event)
                }
            }
            else if (snapshot == null) {
                result = Err(CartNotFound(event.id))
                null
            }
            else {
                if (snapshot.version == event.sequenceNumber - 1) {
                    val updated = snapshot.applyEvent(event)
                    eventsByCart.getValue(event.id).add(event)
                    updated
                }
                else {
                    result = Err(
                        CartVersionConflict(event.id, snapshot.version, event.sequenceNumber)
                    )
                    snapshot
                }
            }
        }

        // Emit outside compute so that subscribers never run while holding the map's lock
        if (result.isOk) {
            _events.tryEmit(event)
        }
        return result
    }

    private fun replay(entityEvents: List<CartEvent>): Cart {
        val createEvent = entityEvents[0] as CartCreated
        return entityEvents
            .asSequence()
            .drop(1)
            .fold(Cart.applyCreate(createEvent)) { cart, event ->
                cart.applyEvent(event)
            }
    }
}
