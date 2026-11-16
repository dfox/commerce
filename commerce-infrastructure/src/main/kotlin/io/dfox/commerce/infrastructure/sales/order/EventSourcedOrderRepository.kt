package io.dfox.commerce.infrastructure.sales.order

import io.dfox.commerce.infrastructure.avro.OrderAvro
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.order.*
import io.dfox.commerce.domain.Page
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedAggregateRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec

/**
 * Orders saved as their events in the orders topic, with each one's current state and its events
 * kept in the store, each event under its own key, for the admin's log of it. Orders are locked
 * optimistically, as carts are: a change is saved only if the order is still at the version its
 * command was handled on. What other contexts should hear of a change is published afterwards,
 * from the orders topic, by an `IntegrationEventTranslator`. Orders are indexed newest first, so a
 * page is read from its starting place rather than by sorting every order, and each return names its order, so finding
 * an order by a return reads one key.
 */
class EventSourcedOrderRepository(
    orders: AggregateLog<OrderEvent>,
    store: Store
) : EventSourcedAggregateRepository<OrderId, OrderEvent, OrderRepositoryError>(
    aggregates = orders,
    store,
    keyOf = OrderEvent::orderId,
    mapping = OrderAvro,
    family = OrderRepositoryError::class
), OrderRepository {

    override suspend fun findPage(after: OrderCursor?, size: Int): Page<Order, OrderCursor> =
        read {
            val members = store.findMembers(NEWEST_FIRST, after?.let { memberOf(it) }, size + 1)
            val keys = members.map { IndexMembers.idOf(it).toString() }
            val found = store.findAll(ORDERS, keys)
            Page.of(keys.asSequence().mapNotNull { found[it] }, size, OrderCursor::of)
        }

    override suspend fun findById(id: OrderId): Order? = read(id) { store.find(ORDERS, id.toString()) }

    override suspend fun findByReturn(returnId: ReturnId): Order? =
        read {
            store.find(ORDER_IDS_BY_RETURN, returnId.toString())?.let { orderId -> store.find(ORDERS, orderId) }
        }

    override suspend fun findEvents(orderId: OrderId, fromSequenceNumber: Int, toSequenceNumber: Int): List<OrderEvent> =
        read(orderId) {
            val current = store.find(ORDERS, orderId.toString())
            if (current == null) {
                emptyList()
            }
            else {
                findEvents(orderId, fromSequenceNumber.coerceAtLeast(0)..minOf(toSequenceNumber, current.version))
            }
        }

    // An order's sequence numbers start at 0, so version n is its first n + 1 events
    override suspend fun findVersion(id: OrderId, version: Int): Order? =
        read(id) {
            val current = store.find(ORDERS, id.toString())
            if (current == null || version !in 0..current.version) null else Order.replay(findEvents(id, 0..version))
        }

    override suspend fun save(event: OrderEvent): Result<Unit, OrderRepositoryError> =
        saving(event) {
            val order = store.find(ORDERS, event.orderId.toString())
            if (event is OrderPlaced) {
                if (order != null) {
                    Err(OrderAlreadyExists(event.orderId))
                }
                else {
                    record(event)
                    Ok(Unit)
                }
            }
            else if (order == null) {
                Err(OrderNotFound(event.orderId))
            }
            else if (order.version != event.sequenceNumber - 1) {
                Err(OrderVersionConflict(event.orderId, order.version, event.sequenceNumber))
            }
            else {
                record(event)
                Ok(Unit)
            }
        }

    override suspend fun readAhead(events: List<OrderEvent>, batch: StoreBatch) =
        batch.readAhead(ORDERS, events.filterNot { it is OrderPlaced }.map { it.orderId.toString() })

    override suspend fun apply(event: OrderEvent, batch: StoreBatch) {
        val key = event.orderId.toString()
        val applied = if (event is OrderPlaced) {
            Order.applyPlaced(event).also { placed -> batch.index(NEWEST_FIRST, memberOf(OrderCursor.of(placed))) }
        }
        else {
            val order = batch.find(ORDERS, key)
                ?: throw IllegalStateException("${event.orderId} was changed before it was placed")
            order.applyEvent(event)
        }
        if (event is ReturnStarted) {
            batch.put(ORDER_IDS_BY_RETURN, event.returnId.toString(), key)
        }
        batch.put(ORDERS, key, applied)
        batch.put(EVENTS, eventKey(event.orderId, event.sequenceNumber), event)
    }

    private suspend fun findEvents(id: OrderId, sequenceNumbers: IntRange): List<OrderEvent> {
        val keys = sequenceNumbers.map { eventKey(id, it) }
        val found = store.findAll(EVENTS, keys)
        return keys.map { key -> found[key] ?: throw IllegalStateException("No event $key, though its order is past it") }
    }

    companion object {
        val ORDERS = ValueSpec<Order>("orders")
        val EVENTS = ValueSpec<OrderEvent>("order-events")
        val ORDER_IDS_BY_RETURN = ValueSpec<String>("order-ids-by-return")
        const val NEWEST_FIRST = "orders-newest-first"

        // An order's place never changes, since it's when the order was placed
        private fun memberOf(cursor: OrderCursor) = IndexMembers.newestFirst(cursor.placedAt, cursor.orderId.value)

        private fun eventKey(id: OrderId, sequenceNumber: Int) = "$id/$sequenceNumber"
    }
}
