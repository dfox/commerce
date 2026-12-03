package io.dfox.commerce.domain.sales.cart

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import kotlin.time.Instant

/** Where carts are saved, as their events, and found again */
interface CartRepository {
    /**
     * Finds a cart as it is now.
     *
     * @param id the cart's ID
     * @return the cart, or null if there's no such cart, which includes one that expired
     */
    suspend fun findCart(id: CartId): Cart?

    /**
     * Finds the carts that have gone unchanged for long enough to expire, a page at a time. A cart
     * that a checkout holds is among them, though it can't expire until the checkout ends.
     *
     * @param at the time to judge them by
     * @param after the place to start after, or null to start with the first
     * @param size the most carts the page holds
     * @return a page of the carts due to expire at [at], longest unchanged first
     */
    suspend fun findDue(at: Instant, after: CartCursor?, size: Int): Page<Cart, CartCursor>

    /**
     * Finds a cart's saved events.
     *
     * @param cartId the cart's ID
     * @param fromSequenceNumber the first event's sequence number
     * @return the events from [fromSequenceNumber] onwards, in order, or an empty list if there are
     * none, which includes a cart that doesn't exist
     */
    suspend fun findEvents(cartId: CartId, fromSequenceNumber: Int): List<CartEvent>

    /**
     * Saves an event, if the cart is still at the version its command was handled on. Saving a
     * [CartExpired] or [CartMerged] removes the cart, and its ID can't be used for a new one.
     *
     * @param event the event to save
     * @return nothing if it's saved, or a [CartRepositoryError] saying why it wasn't
     */
    suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError>
}
