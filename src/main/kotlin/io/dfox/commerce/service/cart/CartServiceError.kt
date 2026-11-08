package io.dfox.commerce.service.cart

import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure

sealed interface CartServiceError : ServiceError {
    data class CartNotFound(val cartId: Uuid): CartServiceError

    data class ItemNotInCart(val cartId: Uuid, val productId: Uuid): CartServiceError

    data class InvalidQuantity(val quantity: Int): CartServiceError

    data class QuantityLimitExceeded(
        val cartId: Uuid,
        val productId: Uuid,
        val existingQuantity: Int,
        val requestedQuantity: Int
    ): CartServiceError

    data class CartChanged(val cartId: Uuid): CartServiceError

    data class ProductNotFound(val productId: Uuid): CartServiceError

    data class InsufficientStock(val shortages: List<ProductShortage>): CartServiceError

    data class CheckoutInProgress(val cartId: Uuid): CartServiceError

    data class CartSnapshotFailed(
        override val createdAt: Instant,
        val cartId: Uuid,
        override val cause: Exception
    ): ServiceFailure, CartServiceError

    data class CartSnapshotUpdatesFailed(
        override val createdAt: Instant,
        override val cause: Exception
    ): ServiceFailure, CartServiceError
}
