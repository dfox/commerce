package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.cart.CartId
import kotlin.time.Instant

interface CheckoutRepository {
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

    suspend fun save(event: CheckoutEvent): Result<Unit, CheckoutRepositoryError>
}
