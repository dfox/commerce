package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.cart.CartId
import kotlin.time.Instant

/** Where checkouts are saved, as their events, and found again */
interface CheckoutRepository {
    /**
     * Chooses an ID for a new checkout. The repository chooses it, so that it can keep a cart's
     * checkouts together, which is how it finds a cart's open checkout.
     *
     * @param cartId the cart being bought
     * @return the ID
     */
    fun newId(cartId: CartId): CheckoutId

    /**
     * Finds a checkout as it is now.
     *
     * @param id the checkout's ID
     * @return the checkout, or null if there's no such checkout
     */
    suspend fun findById(id: CheckoutId): Checkout?

    /**
     * Finds a cart's checkout that's active or completing, which can be one that's due to expire
     * but hasn't been ended yet.
     *
     * @param cartId the cart
     * @return the checkout, or null if the cart has none open
     */
    suspend fun findOpen(cartId: CartId): Checkout?

    /**
     * Finds the active checkouts that are due to expire, a page at a time. A checkout that was due
     * but couldn't be expired stays due, so starting after it is what moves a sweep on past it.
     *
     * @param at the time to judge them by
     * @param after the place to start after, or null to start with the soonest
     * @param size the most checkouts the page holds
     * @return a page of checkouts due to expire at [at], soonest first
     */
    suspend fun findDue(at: Instant, after: CheckoutCursor?, size: Int): Page<Checkout, CheckoutCursor>

    /**
     * Finds the checkouts that have been being paid for since before a time. Only a checkout that's
     * being paid for right now is completing, so there are only ever a few.
     *
     * @param since the time
     * @return the checkouts, or an empty list if there are none
     */
    suspend fun findCompleting(since: Instant): List<Checkout>

    /**
     * Saves an event, if the checkout is still at the version its command was handled on, and
     * publishes what other contexts should hear of it in the same step.
     *
     * @param event the event to save
     * @return nothing if it's saved, or a [CheckoutRepositoryError] saying why it wasn't
     */
    suspend fun save(event: CheckoutEvent): Result<Unit, CheckoutRepositoryError>
}
