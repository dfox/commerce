package io.dfox.commerce.service

import kotlin.uuid.Uuid

sealed interface CartServiceError

data class CartNotFound(val cartId: Uuid): CartServiceError, CheckoutServiceError

data class ItemNotInCart(val cartId: Uuid, val productId: Uuid): CartServiceError

data class InvalidQuantity(val quantity: Int): CartServiceError

data class QuantityLimitExceeded(
    val cartId: Uuid,
    val productId: Uuid,
    val existingQuantity: Int,
    val requestedQuantity: Int
): CartServiceError

data class CartChanged(val cartId: Uuid): CartServiceError, CheckoutServiceError

data class ProductNotFound(val productId: Uuid): CartServiceError

data class ProductShortage(
    val productId: Uuid,
    val name: String,
    val requested: Int,
    val available: Int
)

data class InsufficientStock(
    val shortages: List<ProductShortage>
): CartServiceError, CheckoutServiceError

data class CheckoutInProgress(val cartId: Uuid): CartServiceError, CheckoutServiceError
