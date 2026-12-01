package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.published.ProductId
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.published.Sku
import kotlinx.coroutines.flow.Flow

/**
 * Where products are saved, as their events, and found again, as they are now or as they were at
 * any version. Lists of products come from the product search instead, since they're ordered by
 * name in each language.
 */
interface ProductRepository {
    /**
     * Chooses an ID for a new product. The repository chooses it, so that it can keep products
     * with the same SKU together, which is how it tells whether a SKU is taken.
     *
     * @param sku the new product's SKU
     * @return the ID
     */
    fun newId(sku: Sku): ProductId

    /**
     * Finds a product as it is now.
     *
     * @param id the product's ID
     * @return the product, or null if there's no such product
     */
    suspend fun findById(id: ProductId): Product?

    /**
     * Finds a product by its SKU.
     *
     * @param sku the SKU
     * @return the product, or null if no product has [sku]
     */
    suspend fun findBySku(sku: Sku): Product?

    /**
     * Finds several products at once.
     *
     * @param ids the products' IDs
     * @return the products that exist, by ID, leaving out any that doesn't
     */
    suspend fun findByIds(ids: Set<ProductId>): Map<ProductId, Product>

    /**
     * Finds a product as it was at one of its versions, such as the one a cart item was added at.
     *
     * @param id the product's ID
     * @param version the version
     * @return the product at [version], or null if it doesn't exist or never had that version
     */
    suspend fun findVersion(id: ProductId, version: Int): Product?

    /**
     * Finds some of a product's saved events.
     *
     * @param productId the product's ID
     * @param fromSequenceNumber the first event's sequence number
     * @param toSequenceNumber the last event's sequence number, or its latest if that's earlier
     * @return the events, in order, or an empty list if there are none, which includes a product
     * that doesn't exist
     */
    suspend fun findEvents(
        productId: ProductId,
        fromSequenceNumber: Int,
        toSequenceNumber: Int = Int.MAX_VALUE
    ): List<ProductEvent>

    /**
     * Saves an event, if the product is still at the version its command was handled on.
     *
     * @param event the event to save
     * @return nothing if it's saved, or a [ProductRepositoryError] saying why it wasn't, such as
     * [DuplicateSku]
     */
    suspend fun save(event: ProductEvent): Result<Unit, ProductRepositoryError>
}
