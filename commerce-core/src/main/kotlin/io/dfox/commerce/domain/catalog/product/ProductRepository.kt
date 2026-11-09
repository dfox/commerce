package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.published.ProductId
import com.github.michaelbull.result.Result
import kotlinx.coroutines.flow.SharedFlow

interface ProductRepository {
    /** Saved events, starting with some recent ones for each new subscriber */
    val events: SharedFlow<ProductEvent>

    suspend fun findAll(): List<Product>
    suspend fun findById(id: ProductId): Product?
    suspend fun findByIds(ids: Set<ProductId>): Map<ProductId, Product>

    /**
     * The product as it was at [version], rebuilt from its events. Null if the product doesn't
     * exist or never had that version.
     */
    suspend fun findVersion(id: ProductId, version: Int): Product?

    /**
     * The product's saved events from [fromSequenceNumber] onwards, in order. Empty if there
     * are none, which includes a product that doesn't exist.
     */
    suspend fun findEvents(productId: ProductId, fromSequenceNumber: Int): List<ProductEvent>

    suspend fun save(event: ProductEvent): Result<Unit, ProductRepositoryError>
}
