package io.dfox.commerce.domain.sales.cart

import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutId
import kotlin.time.Instant
import io.dfox.commerce.domain.DomainEvent

sealed interface CartEvent : DomainEvent {
    val id: CartId
    val createdAt: Instant
    val sequenceNumber: Int
}

@ConsistentCopyVisibility
data class CartCreated private constructor (
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
): CartEvent {
    constructor(id: CartId, createdAt: Instant): this(id, 0, createdAt)
}

/** [productVersion] is the product's version when it was added, so the cart can show what's changed since. */
data class CartItemAdded(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId,
    val productVersion: Int,
    val quantity: Int,
): CartEvent

data class CartItemQuantityUpdated(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId,
    val quantity: Int
): CartEvent

/** The item now records [productVersion] of its product, so only changes made after it are shown. */
data class CartItemProductVersionChanged(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId,
    val productVersion: Int
): CartEvent

data class CartItemRemoved(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId
): CartEvent

/** A checkout of the cart started, so its items can't change until it ends. */
data class CartCheckoutStarted(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val checkoutId: CheckoutId
): CartEvent

/** The checkout ended without a sale, such as by being cancelled or expiring, so the cart can change. */
data class CartCheckoutEnded(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val checkoutId: CheckoutId
): CartEvent

/** The cart's items were bought by the checkout, which leaves the cart empty and reusable. */
data class CartCheckedOut(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val checkoutId: CheckoutId
): CartEvent

/** No one changed the cart for long enough that it was reaped, so it's gone, and its ID can't be used again. */
data class CartExpired(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
): CartEvent
