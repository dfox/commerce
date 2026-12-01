package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId

/** Why a [CheckoutRepository] couldn't save a checkout's event */
sealed interface CheckoutRepositoryError : CheckoutError

/**
 * A new checkout's ID was already taken.
 *
 * @property checkoutId the ID
 */
data class CheckoutAlreadyExists(val checkoutId: CheckoutId): CheckoutRepositoryError

/**
 * An event was for a checkout that doesn't exist.
 *
 * @property checkoutId the checkout's ID
 */
data class CheckoutNotFound(val checkoutId: CheckoutId): CheckoutRepositoryError

/**
 * Another change to the checkout was saved first, so the event doesn't follow on from it.
 *
 * @property checkoutId the checkout's ID
 * @property currentVersion the version the checkout is at now
 * @property sequenceNumber the event's sequence number, which doesn't follow [currentVersion]
 */
data class CheckoutVersionConflict(
    val checkoutId: CheckoutId,
    val currentVersion: Int,
    val sequenceNumber: Int
): CheckoutRepositoryError
