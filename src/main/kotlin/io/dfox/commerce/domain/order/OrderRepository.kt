package io.dfox.commerce.domain.order

import com.github.michaelbull.result.Result
import kotlinx.coroutines.flow.SharedFlow
import kotlin.uuid.Uuid

interface OrderRepository {
    /** Saved events, starting with some recent ones for each new subscriber */
    val events: SharedFlow<OrderEvent>

    /** Every order, newest first */
    suspend fun findAll(): List<Order>

    suspend fun findById(id: Uuid): Order?

    suspend fun save(event: OrderEvent): Result<Unit, OrderRepositoryError>
}
