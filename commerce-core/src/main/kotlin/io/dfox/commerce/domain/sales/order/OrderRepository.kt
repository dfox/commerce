package io.dfox.commerce.domain.sales.order

import com.github.michaelbull.result.Result
import kotlinx.coroutines.flow.SharedFlow

interface OrderRepository {
    /** Saved events, starting with some recent ones for each new subscriber */
    val events: SharedFlow<OrderEvent>

    /** Every order, newest first */
    suspend fun findAll(): List<Order>

    suspend fun findById(id: OrderId): Order?

    /** Every saved event, in the order they were saved, for rebuilding what's derived from them */
    suspend fun findEvents(): List<OrderEvent>

    suspend fun save(event: OrderEvent): Result<Unit, OrderRepositoryError>
}
