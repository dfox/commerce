package io.dfox.commerce.domain.sales.shopper

import com.github.michaelbull.result.Result

/** Where shoppers are saved, as their events, and found again */
interface ShopperRepository {
    /**
     * Finds a shopper as they are now.
     *
     * @param id the shopper's ID
     * @return the shopper, or null if there's no such shopper, which includes one who has never had
     * a cart
     */
    suspend fun findShopper(id: ShopperId): Shopper?

    /**
     * Saves an event, if the shopper is still at the version its command was handled on.
     *
     * @param event the event to save
     * @return nothing if it's saved, or a [ShopperRepositoryError] saying why it wasn't
     */
    suspend fun save(event: ShopperEvent): Result<Unit, ShopperRepositoryError>
}
