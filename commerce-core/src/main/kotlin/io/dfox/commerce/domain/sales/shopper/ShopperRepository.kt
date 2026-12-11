package io.dfox.commerce.domain.sales.shopper

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import kotlin.time.Instant

/** Where shoppers are saved, as their events, and found again */
interface ShopperRepository {
    /**
     * Finds a shopper as they are now.
     *
     * @param id the shopper's ID
     * @return the shopper, or null if there's no such shopper, which includes one who has never had
     * a cart, and one who left
     */
    suspend fun findShopper(id: ShopperId): Shopper?

    /**
     * Finds the anonymous shoppers who have gone unchanged for long enough that their cart may have
     * gone, a page at a time, so that one whose leaving failed can be tried again.
     *
     * @param at the time to judge them by
     * @param after the place to start after, or null to start with the first
     * @param size the most shoppers the page holds
     * @return a page of the shoppers due at [at], as [Shopper.isDueAt] says, longest unchanged first
     */
    suspend fun findDue(at: Instant, after: ShopperCursor?, size: Int): Page<Shopper, ShopperCursor>

    /**
     * Saves an event, if the shopper is still at the version its command was handled on. A
     * [ShopperLeft] removes the shopper, and their ID can't be used again.
     *
     * @param event the event to save
     * @return nothing if it's saved, or a [ShopperRepositoryError] saying why it wasn't
     */
    suspend fun save(event: ShopperEvent): Result<Unit, ShopperRepositoryError>
}
