package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.cart.CartId
import kotlinx.coroutines.flow.SharedFlow
import kotlin.time.Instant

interface CheckoutRepository {
    /** Saved events, starting with some recent ones for each new subscriber */
    val events: SharedFlow<CheckoutEvent>

    suspend fun findById(id: CheckoutId): Checkout?

    /**
     * The cart's checkout that is active or completing, which can be one that's due to expire but
     * hasn't been ended yet. Null if it has none.
     */
    suspend fun findOpen(cartId: CartId): Checkout?

    /** Active checkouts that are due to expire at [at] */
    suspend fun findDue(at: Instant): List<Checkout>

    suspend fun save(event: CheckoutEvent): Result<Unit, CheckoutRepositoryError>
}
