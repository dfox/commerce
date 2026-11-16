package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.OrderId
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.published.ReturnId

interface OrderRepository {
    /**
     * Up to [size] orders, newest first, starting after [after], or with the newest if it's null.
     * Orders placed since [after] was read come before it, so they aren't on later pages.
     */
    suspend fun findPage(after: OrderCursor?, size: Int): Page<Order, OrderCursor>

    suspend fun findById(id: OrderId): Order?

    /** The order that the return belongs to, or null if no order has it */
    suspend fun findByReturn(returnId: ReturnId): Order?

    suspend fun save(event: OrderEvent): Result<Unit, OrderRepositoryError>
}
