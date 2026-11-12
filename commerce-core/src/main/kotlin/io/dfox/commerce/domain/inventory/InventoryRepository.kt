package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.catalog.published.ProductId
import com.github.michaelbull.result.Result

/**
 * Each product's stock, which is its own aggregate. A change that spans products, such as holding
 * stock for a reservation, saves each product's part on its own, so it's run as a process by the
 * inventory service rather than here.
 *
 * A popular product is changed by many checkouts at once, so a command is handled and its event
 * saved while holding the product's own lock, and they take turns, where another aggregate's
 * changes are checked against the version their command was handled on. Only the one product
 * waits.
 */
interface InventoryRepository {
    /** The product's stock, or null if it has never had any */
    suspend fun findItem(productId: ProductId): InventoryItem?

    /** The stock of each of [productIds] that has had any. One that never has is left out. */
    suspend fun findItems(productIds: Set<ProductId>): Map<ProductId, InventoryItem>

    /** The product's saved events from [fromSequenceNumber] onwards, in order. */
    suspend fun findEvents(productId: ProductId, fromSequenceNumber: Int): List<InventoryEvent>

    /**
     * Handles [change] on the product's stock as it is, or as it would be with none, and saves
     * the event it makes, if any, before another change to the product is handled. What the change
     * refuses is returned, and nothing is saved. A [StockReturned] under a restock the product has
     * already taken back is refused with [StockAlreadyReturned].
     */
    suspend fun change(productId: ProductId, change: StockChange): Result<Unit, InventoryError>
}
