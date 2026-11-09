package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId

sealed interface CheckoutRepositoryError : CheckoutError

data class CheckoutAlreadyExists(val checkoutId: CheckoutId): CheckoutRepositoryError

data class CheckoutNotFound(val checkoutId: CheckoutId): CheckoutRepositoryError

/** Another change was saved first, so the checkout is at [actual] rather than the [expected] version */
data class CheckoutVersionConflict(
    val checkoutId: CheckoutId,
    val expected: Int,
    val actual: Int
): CheckoutRepositoryError
