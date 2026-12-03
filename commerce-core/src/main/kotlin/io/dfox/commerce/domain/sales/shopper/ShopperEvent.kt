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
 */
@ConsistentCopyVisibility
data class ShopperCreated private constructor (
    override val id: ShopperId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val cartId: CartId
): ShopperEvent {
    /**
     * Makes the event, which is always a shopper's first.
     *
     * @param id the shopper's ID
     * @param createdAt when they got their first cart
     * @param cartId the cart
     */
    constructor(id: ShopperId, createdAt: Instant, cartId: CartId): this(id, 0, createdAt, cartId)
}

/**
 * A shopper's cart is now another, such as a new one after theirs expired, or one they claimed.
 *
 * @property cartId the cart they have now
 */
data class ShopperCartChanged(
    override val id: ShopperId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val cartId: CartId
): ShopperEvent
