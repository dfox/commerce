package io.dfox.commerce.service.cart

import io.dfox.commerce.domain.cart.CartId
import io.dfox.commerce.domain.product.ProductId
import kotlin.time.Instant
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure

sealed interface CartServiceError : ServiceError {
    data class CartNotFound(val cartId: CartId): CartServiceError

    data class ItemNotInCart(val cartId: CartId, val productId: ProductId): CartServiceError

    data class InvalidQuantity(val quantity: Int): CartServiceError

    data class QuantityLimitExceeded(
        val cartId: CartId,
        val productId: ProductId,
        val existingQuantity: Int,
        val requestedQuantity: Int
    ): CartServiceError

    data class CartChanged(val cartId: CartId): CartServiceError

    data class ProductNotFound(val productId: ProductId): CartServiceError

    data class InsufficientStock(val shortages: List<ProductShortage>): CartServiceError

    /** Products that the cart holds are gone, unlike [ProductNotFound], which is one being added */
    data class ProductsNotFound(val cartId: CartId, val productIds: Set<ProductId>): CartServiceError

    data class CheckoutInProgress(val cartId: CartId): CartServiceError

    data class CartSnapshotFailed(
        override val createdAt: Instant,
        val cartId: CartId,
        override val cause: Exception
    ): ServiceFailure, CartServiceError

    data class CartSnapshotUpdatesFailed(
        override val createdAt: Instant,
        override val cause: Exception
    ): ServiceFailure, CartServiceError
}
