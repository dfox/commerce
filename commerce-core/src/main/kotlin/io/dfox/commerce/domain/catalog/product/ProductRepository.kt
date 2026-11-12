package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.published.ProductId
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.published.Sku

interface ProductRepository {
    /**
     * An ID for a new product with [sku]. The repository chooses it, so that it can keep products
     * with the same SKU together, which is how it tells whether a SKU is taken.
     */
    fun newId(sku: Sku): ProductId

    /**
     * Up to [size] products in SKU order, starting after [after], or with the first if it's null.
     * A product created since with a SKU after [after] is on a later page.
     */
    suspend fun findPage(after: Sku?, size: Int): Page<Product, Sku>
    suspend fun findById(id: ProductId): Product?

    /** The product with [sku], or null if no product has it */
    suspend fun findBySku(sku: Sku): Product?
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
