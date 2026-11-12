package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId

sealed interface CheckoutRepositoryError : CheckoutError

data class CheckoutAlreadyExists(val checkoutId: CheckoutId): CheckoutRepositoryError

data class CheckoutNotFound(val checkoutId: CheckoutId): CheckoutRepositoryError

/** Another change was saved first, so the checkout is at [currentVersion], which an event numbered [sequenceNumber] doesn't follow */
data class CheckoutVersionConflict(
    val checkoutId: CheckoutId,
    val currentVersion: Int,
    val sequenceNumber: Int
): CheckoutRepositoryError
