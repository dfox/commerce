package io.dfox.commerce.domain.sales.cart

import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.shopper.ShopperId
import kotlin.time.Instant
import io.dfox.commerce.domain.DomainEvent

/** Something that happened to a cart */
sealed interface CartEvent : DomainEvent {
    /** The cart it happened to */
    val id: CartId

    /** When it happened */
    val createdAt: Instant

    /** Where it comes in the cart's events, starting at 0 for its creation */
    val sequenceNumber: Int
}

/**
 * A cart was made, empty.
 *
 * @property owner the shopper it belongs to
 */
@ConsistentCopyVisibility
data class CartCreated private constructor (
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val owner: ShopperId
): CartEvent {
    /**
     * Makes the event, which is always a cart's first.
     *
     * @param id the new cart's ID
     * @param owner the shopper it belongs to
     * @param createdAt when it was made
     */
    constructor(id: CartId, owner: ShopperId, createdAt: Instant): this(id, 0, createdAt, owner)
}

/**
 * A product was put in the cart.
 *
 * @property productId the product
 * @property productVersion the product's version when it was added, so the cart can show what's
 * changed since
 * @property quantity how many
 */
data class CartItemAdded(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId,
    val productVersion: Int,
    val quantity: Int,
): CartEvent

/**
 * An item's quantity changed, by the shopper setting it or adding more of the product.
 *
 * @property productId the item's product
 * @property quantity how many it holds now
 */
data class CartItemQuantityUpdated(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId,
    val quantity: Int
): CartEvent

/**
 * The shopper saw what changed in an item's product, so only changes made after this are shown.
 *
 * @property productId the item's product
 * @property productVersion the version the item records now
 */
data class CartItemProductVersionChanged(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId,
    val productVersion: Int
): CartEvent

/**
 * A product was taken out of the cart.
 *
 * @property productId the product
 */
data class CartItemRemoved(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId
): CartEvent

/**
 * A checkout of the cart started, so its items can't change until it ends.
 *
 * @property checkoutId the checkout
 */
data class CartCheckoutStarted(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val checkoutId: CheckoutId
): CartEvent

/**
 * The cart's checkout ended without a sale, such as by being cancelled or expiring, so the cart can
 * change again.
 *
 * @property checkoutId the checkout
 */
data class CartCheckoutEnded(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val checkoutId: CheckoutId
): CartEvent

/**
 * The cart's checkout bought its items, which leaves the cart empty and ready to use again.
 *
 * @property checkoutId the checkout
 */
data class CartCheckedOut(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val checkoutId: CheckoutId
): CartEvent

/** No one changed the cart for long enough that it was removed, and its ID can't be used again */
data class CartExpired(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
): CartEvent
