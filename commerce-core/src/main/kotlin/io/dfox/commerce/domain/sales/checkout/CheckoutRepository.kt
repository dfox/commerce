package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.cart.CartId
import kotlin.time.Instant

interface CheckoutRepository {
    /**
     * An ID for a new checkout of [cartId]. The repository chooses it, so that it can keep a cart's
     * checkouts together, which is how it finds a cart's open checkout.
     */
    fun newId(cartId: CartId): CheckoutId

    suspend fun findById(id: CheckoutId): Checkout?

    /**
     * The cart's checkout that is active or completing, which can be one that's due to expire but
     * hasn't been ended yet. Null if it has none.
     */
    suspend fun findOpen(cartId: CartId): Checkout?

    /**
     * Up to [size] active checkouts that are due to expire at [at], soonest first, starting after
     * [after], or with the soonest if it's null. A checkout that was due but couldn't be expired
     * stays due, so starting after it is what moves a sweep on past it.
     */
    suspend fun findDue(at: Instant, after: CheckoutCursor?, size: Int): Page<Checkout, CheckoutCursor>

    /**
     * The checkouts that have been being paid for since before [at]. Only a checkout that's being
     * paid for right now is completing, so there are only ever a few.
     */
    suspend fun findCompleting(since: Instant): List<Checkout>

    /**
     * The checkout's saved events from [fromSequenceNumber] to [toSequenceNumber], in order, or to
     * its latest if that's earlier. Empty if there are none, which includes a checkout that
     * doesn't exist.
     */
    suspend fun findEvents(
        checkoutId: CheckoutId,
        fromSequenceNumber: Int,
        toSequenceNumber: Int = Int.MAX_VALUE
    ): List<CheckoutEvent>

    /** The checkout as it was at [version]. Null if it doesn't exist or never had that version. */
    suspend fun findVersion(id: CheckoutId, version: Int): Checkout?

    suspend fun save(event: CheckoutEvent): Result<Unit, CheckoutRepositoryError>
}
