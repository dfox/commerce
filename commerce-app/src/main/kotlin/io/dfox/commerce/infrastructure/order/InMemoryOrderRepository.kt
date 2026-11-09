package io.dfox.commerce.infrastructure.order

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.order.*
import io.dfox.commerce.service.eventFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

class InMemoryOrderRepository : OrderRepository {

    private val ordersById = ConcurrentHashMap<OrderId, Order>()

    private val history = ConcurrentLinkedQueue<OrderEvent>()

    private val _events = eventFlow<OrderEvent>()

    override val events: SharedFlow<OrderEvent> = _events.asSharedFlow()

    override suspend fun findAll(): List<Order> =
        ordersById.values.sortedByDescending { it.placedAt }

    override suspend fun findById(id: OrderId): Order? = ordersById[id]

    override suspend fun findEvents(): List<OrderEvent> = history.toList()

    override suspend fun save(event: OrderEvent): Result<Unit, OrderRepositoryError> =
        when (event) {
            is OrderPlaced ->
                if (ordersById.putIfAbsent(event.orderId, Order.applyPlaced(event)) == null) {
                    // Recorded and published only once it's saved, so the history never holds a
                    // refused event
                    history.add(event)
                    val _ = _events.tryEmit(event)
                    Ok(Unit)
                }
                else {
                    Err(OrderAlreadyExists(event.orderId))
                }
        }
}
