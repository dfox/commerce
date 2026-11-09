package io.dfox.commerce.infrastructure.sales.order

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.onOk
import io.dfox.commerce.domain.sales.order.*
import io.dfox.commerce.service.eventFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Orders are locked optimistically, as carts are: a change is saved only if the order is still at
 * the version it was decided from, which is checked inside [ConcurrentHashMap.compute].
 */
class InMemoryOrderRepository : OrderRepository {

    private val ordersById = ConcurrentHashMap<OrderId, Order>()

    private val history = ConcurrentLinkedQueue<OrderEvent>()

    private val _events = eventFlow<OrderEvent>()

    override val events: SharedFlow<OrderEvent> = _events.asSharedFlow()

    override suspend fun findAll(): List<Order> =
        ordersById.values.sortedByDescending { it.placedAt }

    override suspend fun findById(id: OrderId): Order? = ordersById[id]

    override suspend fun findEvents(): List<OrderEvent> = history.toList()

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
            // Recorded under the order's lock, so its events are in the history in sequence, and
            // only once saved, so the history never holds a refused event
            if (result.isOk) {
                history.add(event)
            }
            saved
        }

        // Emit outside compute so that subscribers never run while holding the map's lock
        return result.onOk {
            _events.tryEmit(event)
        }
    }
}
