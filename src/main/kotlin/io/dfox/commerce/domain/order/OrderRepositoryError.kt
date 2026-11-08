package io.dfox.commerce.domain.order

import kotlin.uuid.Uuid

sealed interface OrderRepositoryError

data class OrderAlreadyExists(val orderId: Uuid): OrderRepositoryError
