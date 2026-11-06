package io.dfox.commerce.domain

import com.github.michaelbull.result.Result
import kotlinx.coroutines.flow.SharedFlow
import kotlin.uuid.Uuid

interface ProductRepository {
    /** Saved events, starting with up to [EVENT_REPLAY_SIZE] recent ones for each new subscriber */
    val events: SharedFlow<ProductEvent>

    suspend fun findAll(): List<Product>
    suspend fun findById(id: Uuid): Product?
    suspend fun findByIds(ids: Set<Uuid>): Map<Uuid, Product>

    /**
     * The product's saved events from [fromSequenceNumber] onwards, in order. Empty if there
     * are none, which includes a product that doesn't exist.
     */
    suspend fun findEvents(productId: Uuid, fromSequenceNumber: Int): List<ProductEvent>

    suspend fun save(event: ProductEvent): Result<Unit, ProductRepositoryError>

    companion object {
        const val EVENT_REPLAY_SIZE = 5
    }
}
