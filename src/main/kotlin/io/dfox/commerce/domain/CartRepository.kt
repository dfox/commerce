package io.dfox.commerce.domain

import com.github.michaelbull.result.Result
import kotlinx.coroutines.flow.SharedFlow
import kotlin.uuid.Uuid

interface CartRepository {
    /** Saved events, starting with up to [EVENT_REPLAY_SIZE] recent ones for each new subscriber */
    val events: SharedFlow<CartEvent>

    suspend fun findCart(id: Uuid): Cart?
    suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError>

    companion object {
        const val EVENT_REPLAY_SIZE = 5
    }
}

