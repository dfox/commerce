package io.dfox.commerce.infrastructure.sales.order

import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.order.*
import io.dfox.commerce.domain.Page
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryLogTransactions
import io.dfox.commerce.infrastructure.messaging.Publication
import io.dfox.commerce.infrastructure.messaging.TopicRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs

/**
 * Orders saved as their events in the orders topic, with each one's current state held in memory.
 * Orders are locked optimistically, as carts are: a change is saved only if the order is still at
 * the version it was decided from. What other contexts should hear of a change goes to [sales] in
 * the same transaction. Orders are also indexed newest first, so a page is read from its starting
 * place rather than by sorting every order.
 */
class TopicOrderRepository(
    orders: AggregateLog<OrderEvent> = AggregateLog(InMemoryEventLog(TopicSpecs.orders), InMemoryLogTransactions),
    private val sales: EventLog<SalesIntegrationEvent> = InMemoryEventLog(TopicSpecs.sales)
) : TopicRepository<OrderId, OrderEvent>(orders, OrderEvent::orderId), OrderRepository {

    private val ordersById = ConcurrentHashMap<OrderId, Order>()

    // An order's place never changes, since it's when the order was placed. It's indexed just
    // before the order is stored, so a page skips one that isn't stored yet.
    private val idsByPlace = ConcurrentSkipListMap<OrderCursor, OrderId>()

    override suspend fun findPage(after: OrderCursor?, size: Int): Page<Order, OrderCursor> =
        read {
            val ids = if (after == null) idsByPlace.values else idsByPlace.tailMap(after, false).values
            Page.of(ids.asSequence().mapNotNull { id -> ordersById[id] }, size, OrderCursor::of)
        }

    override suspend fun findById(id: OrderId): Order? = read(id) { ordersById[id] }

    override suspend fun findByReturn(returnId: ReturnId): Order? =
        read { ordersById.values.find { order -> order.findReturn(returnId) != null } }

    override suspend fun save(event: OrderEvent): Result<Unit, OrderRepositoryError> =
        withLock(event.orderId) {
            val order = ordersById[event.orderId]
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

    override fun apply(event: OrderEvent) {
        val applied = if (event is OrderPlaced) {
            Order.applyPlaced(event).also { placed -> val _ = idsByPlace.put(OrderCursor.of(placed), placed.id) }
        }
        else {
            val order = ordersById[event.orderId]
                ?: throw IllegalStateException("${event.orderId} was changed before it was placed")
            order.applyEvent(event)
        }
        ordersById[applied.id] = applied
    }

    override fun forget(key: OrderId) {
        ordersById.remove(key)?.let { order -> val _ = idsByPlace.remove(OrderCursor.of(order)) }
    }
}
