package io.dfox.commerce.domain.sales.cart


/** Why a [CartRepository] couldn't save a cart's event */
sealed interface CartRepositoryError : CartError

/**
 * A new cart's ID was already taken, by a cart that exists or one that expired.
 *
 * @property cartId the ID
 */
data class CartAlreadyExists(val cartId: CartId): CartRepositoryError

/**
 * An event was for a cart that doesn't exist, which includes one that expired.
 *
 * @property cartId the cart's ID
 */
data class CartNotFound(val cartId: CartId): CartRepositoryError

/**
 * Another change to the cart was saved first, so the event doesn't follow on from it.
 *
 * @property cartId the cart's ID
 * @property currentVersion the version the cart is at now
 * @property sequenceNumber the event's sequence number, which doesn't follow [currentVersion]
 */
data class CartVersionConflict(
    val cartId: CartId,
    val currentVersion: Int,
    val sequenceNumber: Int
): CartRepositoryError
