package io.dfox.commerce.service

import kotlin.time.Instant
import kotlin.uuid.Uuid

sealed interface CartServiceError : ServiceError

data class CartNotFound(val cartId: Uuid): CartServiceError, CheckoutServiceError

data class ItemNotInCart(val cartId: Uuid, val productId: Uuid): CartServiceError

data class InvalidQuantity(val quantity: Int): CartServiceError, AdminServiceError

data class QuantityLimitExceeded(
    val cartId: Uuid,
    val productId: Uuid,
    val existingQuantity: Int,
    val requestedQuantity: Int
): CartServiceError

data class CartChanged(val cartId: Uuid): CartServiceError, CheckoutServiceError

data class ProductNotFound(val productId: Uuid): CartServiceError, AdminServiceError

data class ProductShortage(
    val productId: Uuid,
    val name: String,
    val requested: Int,
    val available: Int
)

data class InsufficientStock(
    val shortages: List<ProductShortage>
): CartServiceError, CheckoutServiceError, AdminServiceError

data class CheckoutInProgress(val cartId: Uuid): CartServiceError, CheckoutServiceError

/** One cart's snapshot couldn't be updated, which doesn't stop the others. */
data class CartSnapshotFailed(
    override val createdAt: Instant,
    val cartId: Uuid,
    override val cause: Exception
): ServiceFailure

data class CartSnapshotUpdatesFailed(
    override val createdAt: Instant,
    override val cause: Exception
): ServiceFailure
