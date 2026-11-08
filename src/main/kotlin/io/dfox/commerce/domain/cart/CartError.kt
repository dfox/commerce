package io.dfox.commerce.domain.cart

import kotlin.uuid.Uuid

sealed interface CartError

data class InvalidQuantity(val quantity: Int): CartError

data class QuantityLimitExceeded(
    val productId: Uuid,
    val existingQuantity: Int,
    val requestedQuantity: Int
): CartError

data class ItemNotInCart(val productId: Uuid): CartError

/** A checkout holds the cart, so its items can't change until that checkout ends */
data class CheckoutInProgress(val reservationId: Uuid): CartError
