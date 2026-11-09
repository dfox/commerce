package io.dfox.commerce.domain.sales.cart


sealed interface CartRepositoryError : CartError

data class CartAlreadyExists(val cartId: CartId): CartRepositoryError

data class CartNotFound(val cartId: CartId): CartRepositoryError

data class CartVersionConflict(
    val cartId: CartId,
    val currentVersion: Int,
    val sequenceNumber: Int
): CartRepositoryError