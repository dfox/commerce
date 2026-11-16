package io.dfox.commerce.domain.sales.cart

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import kotlin.time.Instant

/** How many snapshots changed, and why any carts' snapshots could not be updated */
data class SnapshotUpdates(
    val updated: Int,
    val failures: Map<CartId, Exception>
)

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
     * The cart's saved events from [fromSequenceNumber] to [toSequenceNumber], in order, or to
     * its latest if that's earlier. Empty if there are none, which includes a cart that doesn't
     * exist or has expired.
     */
    suspend fun findEvents(
        cartId: CartId,
        fromSequenceNumber: Int,
        toSequenceNumber: Int = Int.MAX_VALUE
    ): List<CartEvent>

    /**
     * The cart as it was at [version]. Null if it doesn't exist, has expired or never had that
     * version.
     */
    suspend fun findVersion(id: CartId, version: Int): Cart?

    /**
     * Saves [event] if the cart is still at the version its command was handled on. Saving a
     * [CartExpired] removes the cart, and its ID can't be used for a new one.
     */
    suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError>

    /**
     * Brings the snapshots up to date with the saved events. A cart that fails is reported
     * in the result and doesn't stop the others from being updated.
     * [findCart] is correct however far behind they are, but has more events to replay.
     */
    suspend fun updateSnapshots(): SnapshotUpdates
}

