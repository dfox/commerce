package io.dfox.commerce.domain.sales.shopper

import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.sales.cart.CartId

/** Why a shopper refused a command */
sealed interface ShopperError : DomainError

/**
 * The shopper already has the cart they were given, or it's already waiting to be merged into theirs.
 *
 * @property cartId the cart
 */
data class SameCart(val cartId: CartId): ShopperError

/**
 * The cart isn't one waiting to be merged into the shopper's.
 *
 * @property cartId the cart
 */
data class CartNotWaiting(val cartId: CartId): ShopperError

/**
 * A signed-in shopper is kept, since their ID is their account's, which comes back, and a removed
 * ID can't be used again.
 *
 * @property shopperId the shopper
 */
data class ShopperSignedIn(val shopperId: ShopperId): ShopperError

/**
 * The cart isn't the shopper's now, such as one they've had since replaced.
 *
 * @property cartId the cart
 */
data class NotTheirCart(val cartId: CartId): ShopperError

/** Why a [ShopperRepository] couldn't save a shopper's event */
sealed interface ShopperRepositoryError : ShopperError

/**
 * A new shopper's ID was already taken.
 *
 * @property shopperId the ID
 */
data class ShopperAlreadyExists(val shopperId: ShopperId): ShopperRepositoryError

/**
 * A new shopper's ID was one that left and was removed, which can't be used again, as when an
 * anonymous shopper's session outlives the cart that kept them.
 *
 * @property shopperId the ID
 */
data class ShopperRemoved(val shopperId: ShopperId): ShopperRepositoryError

/**
 * An event was for a shopper that doesn't exist.
 *
 * @property shopperId the shopper's ID
 */
data class ShopperNotFound(val shopperId: ShopperId): ShopperRepositoryError

/**
 * Another change to the shopper was saved first, so the event doesn't follow on from it.
 *
 * @property shopperId the shopper's ID
 * @property currentVersion the version the shopper is at now
 * @property sequenceNumber the event's sequence number, which doesn't follow [currentVersion]
 */
data class ShopperVersionConflict(
    val shopperId: ShopperId,
    val currentVersion: Int,
    val sequenceNumber: Int
): ShopperRepositoryError
