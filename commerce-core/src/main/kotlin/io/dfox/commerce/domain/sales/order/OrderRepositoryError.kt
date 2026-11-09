package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.OrderId

sealed interface OrderRepositoryError : OrderError

data class OrderAlreadyExists(val orderId: OrderId): OrderRepositoryError

data class OrderNotFound(val orderId: OrderId): OrderRepositoryError

/** Another change was saved first, so the order is at [actual] rather than the [expected] version */
data class OrderVersionConflict(
    val orderId: OrderId,
    val expected: Int,
    val actual: Int
): OrderRepositoryError
