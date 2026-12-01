package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.OrderId

/** Why an [OrderRepository] couldn't save an order's event */
sealed interface OrderRepositoryError : OrderError

/**
 * A new order's ID was already taken.
 *
 * @property orderId the ID
 */
data class OrderAlreadyExists(val orderId: OrderId): OrderRepositoryError

/**
 * An event was for an order that doesn't exist.
 *
 * @property orderId the order's ID
 */
data class OrderNotFound(val orderId: OrderId): OrderRepositoryError

/**
 * Another change to the order was saved first, so the event doesn't follow on from it.
 *
 * @property orderId the order's ID
 * @property currentVersion the version the order is at now
 * @property sequenceNumber the event's sequence number, which doesn't follow [currentVersion]
 */
data class OrderVersionConflict(
    val orderId: OrderId,
    val currentVersion: Int,
    val sequenceNumber: Int
): OrderRepositoryError
