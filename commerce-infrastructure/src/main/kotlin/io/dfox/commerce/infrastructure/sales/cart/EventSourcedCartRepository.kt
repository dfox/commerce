package io.dfox.commerce.infrastructure.sales.cart

import io.dfox.commerce.infrastructure.avro.CartAvro
import io.dfox.commerce.domain.sales.cart.*
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedAggregateRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.infrastructure.store.ValueSpec
import kotlinx.coroutines.CancellationException
import kotlin.time.Instant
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
 *
 * Carts are indexed by when they last changed, so the sweep reads only those left long enough to
 * expire. An expired cart's events, snapshot and version are removed, leaving only the version
 * it expired at, so that its ID can't be used again. The topic keeps its history.
 */
class EventSourcedCartRepository(
    carts: AggregateLog<CartEvent>,
    store: Store
) : EventSourcedAggregateRepository<CartId, CartEvent, CartRepositoryError>(
    aggregates = carts,
    store,
    keyOf = CartEvent::id,
    mapping = CartAvro,
    family = CartRepositoryError::class
), CartRepository {

    override suspend fun findCart(id: CartId): Cart? = read(id) { rebuild(id) }

    override suspend fun findDue(at: Instant, after: CartCursor?, size: Int): Page<Cart, CartCursor> =
        read {
            val members = store.findMembers(BY_LAST_CHANGE, after?.let { memberOf(it) }, size + 1)
            // A cart that expired since its member was read is gone
            val carts = members.mapNotNull { member -> rebuild(CartId(IndexMembers.idOf(member))) }
            Page.of(carts.asSequence().takeWhile { it.isExpiredAt(at) }, size, CartCursor::of)
        }

    override suspend fun findEvents(cartId: CartId, fromSequenceNumber: Int, toSequenceNumber: Int): List<CartEvent> =
        read(cartId) {
            val version = store.find(VERSIONS, cartId.toString())
            if (version == null) {
                emptyList()
            }
            else {
                findEvents(cartId, fromSequenceNumber.coerceAtLeast(0)..minOf(toSequenceNumber, version))
            }
        }

    // A cart's sequence numbers start at 0, so version n is its first n + 1 events. Carts change
    // a few times in their lives, so replaying from the start is cheap.
    override suspend fun findVersion(id: CartId, version: Int): Cart? =
        read(id) {
            val latest = store.find(VERSIONS, id.toString())
            if (latest == null || version !in 0..latest) null else Cart.replay(findEvents(id, 0..version))
        }

    override suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError> =
        saving(event) {
            val version = store.find(VERSIONS, event.id.toString())
            if (event is CartCreated) {
                if (version != null || store.find(EXPIRED, event.id.toString()) != null) {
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

    // Each event but a creation moves the cart from where its previous event put it
    override suspend fun readAhead(events: List<CartEvent>, batch: StoreBatch) =
        batch.readAhead(EVENTS, events.filterNot { it is CartCreated }.map { eventKey(it.id, it.sequenceNumber - 1) })

    override suspend fun apply(event: CartEvent, batch: StoreBatch) {
        val key = event.id.toString()
        // The cart's place in the index is when its previous event happened, which this one moves
        if (event !is CartCreated) {
            val previous = batch.find(EVENTS, eventKey(event.id, event.sequenceNumber - 1))
                ?: throw IllegalStateException("No event before $event")
            batch.unindex(BY_LAST_CHANGE, memberOf(previous))
        }
        if (event is CartExpired) {
            remove(event, batch)
        }
        else {
            batch.put(EVENTS, eventKey(event.id, event.sequenceNumber), event)
            batch.put(VERSIONS, key, event.sequenceNumber)
            batch.index(BEHIND_SNAPSHOT, key)
            batch.index(BY_LAST_CHANGE, memberOf(event))
        }
    }

    /** Removes everything kept for the cart but the version it expired at */
    private fun remove(event: CartExpired, batch: StoreBatch) {
        val key = event.id.toString()
        (0 until event.sequenceNumber).forEach { sequenceNumber ->
            batch.delete(EVENTS, eventKey(event.id, sequenceNumber))
        }
        batch.delete(VERSIONS, key)
        batch.delete(SNAPSHOTS, key)
        batch.unindex(BEHIND_SNAPSHOT, key)
        batch.put(EXPIRED, key, event.sequenceNumber)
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
            // A save projected since the cart was rebuilt was taken out of the index with it, and
            // an expiry projected since has already removed the snapshot just written
            val version = store.find(VERSIONS, id.toString())
            if (cart != null && version == null) {
                store.write(StoreChanges().delete(SNAPSHOTS, id.toString()))
            }
            else if (cart != null && version != null && version > cart.version) {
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
        /** The version each expired cart expired at */
        val EXPIRED = ValueSpec<Int>("expired-cart-versions")
        const val BEHIND_SNAPSHOT = "carts-behind-snapshot"
        const val BY_LAST_CHANGE = "carts-by-last-change"

        private const val SNAPSHOT_PAGE = 100

        private fun eventKey(cartId: CartId, sequenceNumber: Int) = "$cartId/$sequenceNumber"

        private fun memberOf(event: CartEvent) = IndexMembers.soonestFirst(event.createdAt, event.id.value)

        private fun memberOf(cursor: CartCursor) = IndexMembers.soonestFirst(cursor.updatedAt, cursor.cartId.value)
    }
}
