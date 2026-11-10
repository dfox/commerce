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
import io.dfox.commerce.infrastructure.messaging.InMemoryOutbox
import io.dfox.commerce.infrastructure.messaging.Outbox

/**
 * Orders are locked optimistically, as carts are: a change is saved only if the order is still at
 * the version it was decided from, which is checked inside [ConcurrentHashMap.compute]. Each
 * saved event goes to [eventOutbox], and what other contexts should hear of it to sales' [outbox],
 * in the same step. Orders are also indexed newest first, so a page is read from its starting
 * place rather than by sorting every order.
 */
class InMemoryOrderRepository(
    private val outbox: Outbox<SalesIntegrationEvent> = InMemoryOutbox("sales"),
    private val eventOutbox: Outbox<OrderEvent> = InMemoryOutbox("orders")
) : OrderRepository {

    private val ordersById = ConcurrentHashMap<OrderId, Order>()

    // An order's place never changes, since it's when the order was placed. It's indexed just
    // before the order is stored, so a page skips one that isn't stored yet.
    private val idsByPlace = ConcurrentSkipListMap<OrderCursor, OrderId>()

    override suspend fun findPage(after: OrderCursor?, size: Int): Page<Order, OrderCursor> {
        val ids = if (after == null) idsByPlace.values else idsByPlace.tailMap(after, false).values
        return Page.of(ids.asSequence().mapNotNull { id -> ordersById[id] }, size, OrderCursor::of)
    }

    override suspend fun findById(id: OrderId): Order? = ordersById[id]

    override suspend fun findByReturn(returnId: ReturnId): Order? =
        ordersById.values.find { order -> order.findReturn(returnId) != null }


    override suspend fun save(event: OrderEvent): Result<Unit, OrderRepositoryError> {
        var result: Result<Unit, OrderRepositoryError> = Ok(Unit)

        val _ = ordersById.compute(event.orderId) { _, order ->
            val saved = if (event is OrderPlaced) {
                if (order != null) {
                    result = Err(OrderAlreadyExists(event.orderId))
                    order
                }
                else {
                    Order.applyPlaced(event)
                }
            }
            else if (order == null) {
                result = Err(OrderNotFound(event.orderId))
                null
            }
            else if (order.version != event.sequenceNumber - 1) {
                result = Err(OrderVersionConflict(event.orderId, expected = event.sequenceNumber - 1, actual = order.version))
                order
            }
            else {
                order.applyEvent(event)
            }
            // Under the order's lock, so its events are in the outboxes in sequence, and only
            // once saved, so an outbox never holds one for a refused change
            if (result.isOk && saved != null) {
                eventOutbox.append(event)
                saved.integrationEventFor(event)?.let { outbox.append(it) }
                if (event is OrderPlaced) {
                    val _ = idsByPlace.put(OrderCursor.of(saved), saved.id)
                }
            }
            saved
        }

        return result
    }
}
