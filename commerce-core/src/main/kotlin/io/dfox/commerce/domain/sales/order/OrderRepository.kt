package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.OrderId
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.published.ReturnId

/** Where orders are saved, as their events, and found again */
interface OrderRepository {
    /**
     * Finds a page of the orders, newest first. Orders placed since [after] was read come before
     * it, so they aren't on later pages.
     *
     * @param after the place to start after, or null to start with the newest
     * @param size the most orders the page holds
     * @return a page of orders, with where the next page starts
     */
    suspend fun findPage(after: OrderCursor?, size: Int): Page<Order, OrderCursor>

    /**
     * Finds an order as it is now.
     *
     * @param id the order's ID
     * @return the order, or null if there's no such order
     */
    suspend fun findById(id: OrderId): Order?

    /**
     * Finds the order a return belongs to.
     *
     * @param returnId the return
     * @return the order, or null if no order has the return
     */
    suspend fun findByReturn(returnId: ReturnId): Order?

    /**
     * Saves an event, if the order is still at the version its command was handled on, and
     * publishes what other contexts should hear of it in the same step.
     *
     * @param event the event to save
     * @return nothing if it's saved, or an [OrderRepositoryError] saying why it wasn't
     */
    suspend fun save(event: OrderEvent): Result<Unit, OrderRepositoryError>
}
