package io.dfox.commerce.domain.order


sealed interface OrderRepositoryError

data class OrderAlreadyExists(val orderId: OrderId): OrderRepositoryError
