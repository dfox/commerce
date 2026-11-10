package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.OrderId
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.published.ReturnId

interface OrderRepository {
    /** Every order, newest first */
    suspend fun findAll(): List<Order>

    suspend fun findById(id: OrderId): Order?

    /** The order that the return belongs to, or null if no order has it */
    suspend fun findByReturn(returnId: ReturnId): Order?

    suspend fun save(event: OrderEvent): Result<Unit, OrderRepositoryError>
}
