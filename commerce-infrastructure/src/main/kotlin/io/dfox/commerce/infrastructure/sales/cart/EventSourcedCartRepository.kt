package io.dfox.commerce.infrastructure.sales.cart

import io.dfox.commerce.infrastructure.avro.CartAvro
import io.dfox.commerce.infrastructure.cluster.NodeAnswer
import io.dfox.commerce.domain.sales.cart.*
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.infrastructure.store.ValueSpec
import kotlinx.coroutines.CancellationException
import kotlin.uuid.Uuid

/**
 * Carts saved as their events in the carts topic, with each event kept in the store under its own
 * key, and each cart's latest version. A cart is rebuilt from its events on top of a snapshot,
 * which is only ever made from saved events.
 *
 * The projection notes each cart whose events have moved past its snapshot, so updating the
 * snapshots reads only those carts. A snapshot comes from the cart's events rather than its
 * topic, so it's written by [updateSnapshots] rather than the projection, holding the cart's lock
 * so that no save of the cart on this node is waiting on the projection meanwhile. The lock doesn't
 * cover a save on the node that owns the cart, so the version is read again afterwards, to put
 * back a cart that such a save moved past its new snapshot.
 */
class EventSourcedCartRepository(
    carts: AggregateLog<CartEvent> = AggregateLog(InMemoryEventLog(TopicSpecs.carts)),
    store: Store = InMemoryStore()
) : EventSourcedRepository<CartId, CartEvent>(carts, store, CartEvent::id), CartRepository {

    override suspend fun findCart(id: CartId): Cart? = read(id) { rebuild(id) }

    override suspend fun findEvents(cartId: CartId, fromSequenceNumber: Int): List<CartEvent> =
        read(cartId) {
            val version = store.find(VERSIONS, cartId.toString())
            if (version == null) emptyList() else findEvents(cartId, fromSequenceNumber.coerceAtLeast(0)..version)
        }

    override suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError> =
        saveAtOwner(event, CartAvro, CartRepositoryError::class) { saveHere(event) }

    override val requests: Map<String, suspend (ByteArray) -> NodeAnswer>
        get() = super.requests + saveRequest(CartAvro) { event -> saveHere(event) }

    /** Saves [event] on this node, which owns its stream */
    private suspend fun saveHere(event: CartEvent): Result<Unit, CartRepositoryError> =
        withLock(event.id) {
            val version = store.find(VERSIONS, event.id.toString())
            if (event is CartCreated) {
                if (version != null) {
                    Err(CartAlreadyExists(event.id))
                }
                else {
                    record(event)
                    Ok(Unit)
                }
            }
            else if (version == null) {
                Err(CartNotFound(event.id))
            }
            else if (version == event.sequenceNumber - 1) {
                Cart.checkEvent(event)
                record(event)
                Ok(Unit)
            }
            else {
                Err(CartVersionConflict(event.id, version, event.sequenceNumber))
            }
        }

    override suspend fun apply(event: CartEvent, batch: StoreBatch) {
        val key = event.id.toString()
        batch.put(EVENTS, eventKey(event.id, event.sequenceNumber), event)
        batch.put(VERSIONS, key, event.sequenceNumber)
        batch.index(BEHIND_SNAPSHOT, key)
    }

    override suspend fun updateSnapshots(): SnapshotUpdates {
        val updated = mutableListOf<CartId>()
        val failures = mutableMapOf<CartId, Exception>()
        var after: String? = null
        do {
            val keys = read { store.findMembers(BEHIND_SNAPSHOT, after, SNAPSHOT_PAGE) }
            keys.forEach { key ->
                val id = CartId(Uuid.parse(key))
                try {
                    if (updateSnapshot(id)) {
                        updated.add(id)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures[id] = e
                }
            }
            after = keys.lastOrNull()
        } while (keys.size == SNAPSHOT_PAGE)
        return SnapshotUpdates(updated.size, failures)
    }

    /** Brings the cart's snapshot up to its latest event, saying whether it was behind */
    private suspend fun updateSnapshot(id: CartId): Boolean =
        withLock(id) {
            val snapshot = store.find(SNAPSHOTS, id.toString())
            val cart = rebuild(id)
            val changes = StoreChanges().unindex(BEHIND_SNAPSHOT, id.toString())
            val behind = cart != null && cart.version != snapshot?.version
            if (cart != null && behind) {
                changes.put(SNAPSHOTS, id.toString(), cart)
            }
            store.write(changes)
            // A save projected since the cart was rebuilt was taken out of the index with it
            if (cart != null && (store.find(VERSIONS, id.toString()) ?: 0) > cart.version) {
                store.write(StoreChanges().index(BEHIND_SNAPSHOT, id.toString()))
            }
            behind
        }

    /** The cart as its snapshot and the events since leave it, or null if it has no events */
    private suspend fun rebuild(id: CartId): Cart? {
        // Read the snapshot first: snapshots are only built from saved events, so the version
        // read after it is never behind it
        val snapshot = store.find(SNAPSHOTS, id.toString())
        val version = store.find(VERSIONS, id.toString()) ?: return null
        val from = if (snapshot == null) 0 else snapshot.version + 1
        val newEvents = findEvents(id, from..version)
        return when {
            newEvents.isEmpty() -> snapshot
            snapshot == null -> {
                val createEvent = newEvents[0] as CartCreated
                newEvents.drop(1).fold(Cart.applyCreate(createEvent)) { cart, event -> cart.applyEvent(event) }
            }
            else -> newEvents.fold(snapshot) { cart, event -> cart.applyEvent(event) }
        }
    }

    private suspend fun findEvents(cartId: CartId, sequenceNumbers: IntRange): List<CartEvent> {
        val keys = sequenceNumbers.map { eventKey(cartId, it) }
        val found = store.findAll(EVENTS, keys)
        return keys.map { key -> found[key] ?: throw IllegalStateException("No event $key, though its cart is past it") }
    }

    companion object {
        val EVENTS = ValueSpec<CartEvent>("cart-events")
        val VERSIONS = ValueSpec<Int>("cart-versions")
        val SNAPSHOTS = ValueSpec<Cart>("cart-snapshots")
        const val BEHIND_SNAPSHOT = "carts-behind-snapshot"

        private const val SNAPSHOT_PAGE = 100

        private fun eventKey(cartId: CartId, sequenceNumber: Int) = "$cartId/$sequenceNumber"
    }
}
