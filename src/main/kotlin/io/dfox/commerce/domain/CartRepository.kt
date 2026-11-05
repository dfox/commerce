package io.dfox.commerce.domain

import com.github.michaelbull.result.Result
import kotlin.uuid.Uuid

interface CartRepository {
    suspend fun findCart(id: Uuid): Cart?
    suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError>
}

sealed interface CartRepositoryError : CartError

data class CartAlreadyExists(val cartId: Uuid): CartRepositoryError

data class CartNotFound(val cartId: Uuid): CartRepositoryError

data class CartVersionConflict(
    val cartId: Uuid,
    val currentVersion: Int,
    val sequenceNumber: Int
): CartRepositoryError
