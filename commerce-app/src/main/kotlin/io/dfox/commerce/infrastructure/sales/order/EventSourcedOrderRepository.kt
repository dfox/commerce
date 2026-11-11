package io.dfox.commerce.infrastructure.sales.order

import io.dfox.commerce.infrastructure.avro.OrderAvro
import io.dfox.commerce.infrastructure.cluster.NodeAnswer
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.order.*
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryLogTransactions
import io.dfox.commerce.infrastructure.messaging.Publication
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec

/**
 * Orders saved as their events in the orders topic, with each one's current state kept in the
 * store. Orders are locked optimistically, as carts are: a change is saved only if the order is
 * still at the version it was decided from. What other contexts should hear of a change goes to
 * [sales] in the same transaction. Orders are indexed newest first, so a page is read from its
 * starting place rather than by sorting every order, and each return names its order, so finding
 * an order by a return reads one key.
 */
class EventSourcedOrderRepository(
    orders: AggregateLog<OrderEvent> = AggregateLog(InMemoryEventLog(TopicSpecs.orders), InMemoryLogTransactions),
    private val sales: EventLog<SalesIntegrationEvent> = InMemoryEventLog(TopicSpecs.sales),
    store: Store = InMemoryStore()
) : EventSourcedRepository<OrderId, OrderEvent>(orders, store, OrderEvent::orderId), OrderRepository {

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

    override suspend fun save(event: OrderEvent): Result<Unit, OrderRepositoryError> =
        saveAtOwner(event, OrderAvro, OrderRepositoryError::class) { saveHere(event) }

    override val requests: Map<String, suspend (ByteArray) -> NodeAnswer>
        get() = super.requests + saveRequest(OrderAvro) { event -> saveHere(event) }

    /** Saves [event] on this node, which owns its stream */
    private suspend fun saveHere(event: OrderEvent): Result<Unit, OrderRepositoryError> =
        withLock(event.orderId) {
            val order = store.find(ORDERS, event.orderId.toString())
            val saved = if (event is OrderPlaced) {
                if (order != null) {
                    return@withLock Err(OrderAlreadyExists(event.orderId))
                }
                Order.applyPlaced(event)
            }
            else if (order == null) {
                return@withLock Err(OrderNotFound(event.orderId))
            }
            else if (order.version != event.sequenceNumber - 1) {
                return@withLock Err(OrderVersionConflict(event.orderId, expected = event.sequenceNumber - 1, actual = order.version))
            }
            else {
                order.applyEvent(event)
            }
            // Applied ahead of saving only to learn what sales should hear, so nothing is kept from it
            val told = saved.integrationEventFor(event)
            record(event, alsoPublish = listOfNotNull(told?.let { Publication(sales, it) }))
            Ok(Unit)
        }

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
    }

    companion object {
        val ORDERS = ValueSpec<Order>("orders")
        val ORDER_IDS_BY_RETURN = ValueSpec<String>("order-ids-by-return")
        const val NEWEST_FIRST = "orders-newest-first"

        // An order's place never changes, since it's when the order was placed
        private fun memberOf(cursor: OrderCursor) = IndexMembers.newestFirst(cursor.placedAt, cursor.orderId.value)
    }
}
