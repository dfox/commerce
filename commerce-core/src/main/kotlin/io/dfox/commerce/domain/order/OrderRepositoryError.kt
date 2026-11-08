package io.dfox.commerce.domain.order

import io.dfox.commerce.domain.DomainError


sealed interface OrderRepositoryError : DomainError

data class OrderAlreadyExists(val orderId: OrderId): OrderRepositoryError
