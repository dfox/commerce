package io.dfox.commerce.domain.cart

import kotlin.uuid.Uuid

sealed interface CartRepositoryError : CartError

data class CartAlreadyExists(val cartId: Uuid): CartRepositoryError

data class CartNotFound(val cartId: Uuid): CartRepositoryError

data class CartVersionConflict(
    val cartId: Uuid,
    val currentVersion: Int,
    val sequenceNumber: Int
): CartRepositoryError