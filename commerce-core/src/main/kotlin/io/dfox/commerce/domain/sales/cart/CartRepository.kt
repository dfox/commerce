package io.dfox.commerce.domain.sales.cart

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import kotlin.time.Instant

interface CartRepository {
    /** The cart, or null if there's no such cart, which includes one that expired */
    suspend fun findCart(id: CartId): Cart?

    /**
     * Up to [size] carts that have gone unchanged for long enough to expire at [at], longest
     * unchanged first, starting after [after], or with the first if it's null. A cart that a
     * checkout holds is among them, though it can't expire until the checkout ends.
     */
    suspend fun findDue(at: Instant, after: CartCursor?, size: Int): Page<Cart, CartCursor>

    /**
     * The cart's saved events from [fromSequenceNumber] onwards, in order. Empty if there
     * are none, which includes a cart that doesn't exist.
     */
    suspend fun findEvents(cartId: CartId, fromSequenceNumber: Int): List<CartEvent>

    /**
     * Saves [event] if the cart is still at the version its command was handled on. Saving a
     * [CartExpired] removes the cart, and its ID can't be used for a new one.
     */
    suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError>
}

