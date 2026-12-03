package io.dfox.commerce.domain.sales.shopper

import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.sales.cart.CartId
import kotlin.time.Instant

/** Something that happened to a shopper */
sealed interface ShopperEvent : DomainEvent {
    /** The shopper it happened to */
    val id: ShopperId

    /** When it happened */
    val createdAt: Instant

    /** Where it comes in the shopper's events, starting at 0 for their first */
    val sequenceNumber: Int
}

/**
 * A shopper got their first cart.
 *
 * @property cartId the cart
 * @property signedIn whether they signed in, so their ID is their account's, which comes back,
 * rather than one made for an anonymous shopper
 */
@ConsistentCopyVisibility
data class ShopperCreated private constructor (
    override val id: ShopperId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val cartId: CartId,
    val signedIn: Boolean
): ShopperEvent {
    /**
     * Makes the event, which is always a shopper's first.
     *
     * @param id the shopper's ID
     * @param createdAt when they got their first cart
     * @param cartId the cart
     * @param signedIn whether they signed in
     */
    constructor(id: ShopperId, createdAt: Instant, cartId: CartId, signedIn: Boolean): this(id, 0, createdAt, cartId, signedIn)
}

/**
 * A shopper's cart is now another, such as a new one after theirs expired.
 *
 * @property cartId the cart they have now
 */
data class ShopperCartChanged(
    override val id: ShopperId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val cartId: CartId
): ShopperEvent

/**
 * A shopper was given a cart of another shopper's, as when an anonymous shopper signs in and their
 * cart moves to the account. It's either their cart now, and the one they had waits to be merged
 * into it, or it waits to be merged into theirs.
 *
 * @property cartId the cart they were given
 * @property opened whether it's their cart now, which it is when a checkout holds it, so a shopper
 * who signs in while paying still sees their checkout
 */
data class ShopperCartReceived(
    override val id: ShopperId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val cartId: CartId,
    val opened: Boolean
): ShopperEvent

/**
 * A cart that was waiting to be merged into the shopper's has been, or has gone, so it no longer waits.
 *
 * @property cartId the cart
 */
data class ShopperCartMerged(
    override val id: ShopperId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val cartId: CartId
): ShopperEvent

/**
 * An anonymous shopper's cart expired, or moved to the account they signed in to, so they've left
 * and are removed. Their ID isn't made again, since an anonymous shopper's ID is random.
 *
 * @property cartId the cart that was theirs
 */
data class ShopperLeft(
    override val id: ShopperId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val cartId: CartId
): ShopperEvent
