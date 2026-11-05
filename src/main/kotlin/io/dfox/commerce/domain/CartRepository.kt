package io.dfox.commerce.domain

import com.github.michaelbull.result.Result
import kotlin.uuid.Uuid

interface CartRepository {
    suspend fun findCart(id: Uuid): Cart?
    suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError>
}

