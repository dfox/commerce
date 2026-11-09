package io.dfox.commerce.infrastructure.sales.order

import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.onOk
import io.dfox.commerce.domain.sales.order.*
import io.dfox.commerce.service.eventFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.InMemoryOutbox
import io.dfox.commerce.infrastructure.messaging.Outbox

/**
 * Orders are locked optimistically, as carts are: a change is saved only if the order is still at
 * the version it was decided from, which is checked inside [ConcurrentHashMap.compute]. What other
 * contexts should hear of a change goes to sales' [outbox] in the same step.
 */
class InMemoryOrderRepository(
    private val outbox: Outbox<SalesIntegrationEvent> = InMemoryOutbox("sales")
) : OrderRepository {

    private val ordersById = ConcurrentHashMap<OrderId, Order>()

    private val _events = eventFlow<OrderEvent>()

    override val events: SharedFlow<OrderEvent> = _events.asSharedFlow()

    override suspend fun findAll(): List<Order> =
        ordersById.values.sortedByDescending { it.placedAt }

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
            // Under the order's lock, so its integration events are in the outbox in sequence,
            // and only once saved, so the outbox never holds one for a refused change
            if (result.isOk && saved != null) {
                saved.integrationEventFor(event)?.let { outbox.append(it) }
            }
            saved
        }

        // Emit outside compute so that subscribers never run while holding the map's lock
        return result.onOk {
            _events.tryEmit(event)
        }
    }
}
