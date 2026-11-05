package io.dfox.commerce.domain

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.uuid.Uuid

class InMemoryCartRepository : CartRepository {

    private val snapshots = ConcurrentHashMap<Uuid, Cart>()
    private val events = ConcurrentHashMap<Uuid, CopyOnWriteArrayList<CartEvent>>()
    private val listeners = CopyOnWriteArrayList<(CartEvent) -> Unit>()

    private val logger = LoggerFactory.getLogger(InMemoryCartRepository::class.java)

    override fun addListener(listener: (CartEvent) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    override fun removeListener(listener: (CartEvent) -> Unit) {
        listeners.remove(listener)
    }

    override suspend fun findCart(id: Uuid): Cart? {
        // Read the snapshot first: save appends events before publishing the
        // snapshot, so the events read here are never behind this snapshot.
        // Replay through a Sequence because its single iterator sees a fixed view
        // of the list, whereas List.drop can re-read the list as it grows.

        val snapshot = snapshots[id]
        val entityEvents = events[id]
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
                    events[event.id] = newEvents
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
                    events.getValue(event.id).add(event)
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

        // Notify outside compute so that listeners never run while holding the map's lock
        if (result.isOk) {
            notifyListeners(event)
        }
        return result
    }

    private fun notifyListeners(event: CartEvent) {
        listeners.forEach { listener ->
            // The event is already saved, so a failing listener must not fail the save
            try {
                listener(event)
            }
            catch (e: Exception) {
                logger.error("Cart event listener failed for event: $event", e)
            }
        }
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
