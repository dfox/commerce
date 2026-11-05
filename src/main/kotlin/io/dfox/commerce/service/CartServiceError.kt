package io.dfox.commerce.service

import kotlin.uuid.Uuid

sealed interface CartServiceError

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