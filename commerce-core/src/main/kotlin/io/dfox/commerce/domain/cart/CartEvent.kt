package io.dfox.commerce.domain.cart

import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.inventory.ReservationId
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

/** A checkout of the cart started under the reservation, so its items can't change until it ends. */
data class CartCheckoutStarted(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reservationId: ReservationId
): CartEvent

/** The checkout ended without a sale, such as by being cancelled or expiring, so the cart can change. */
data class CartCheckoutEnded(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reservationId: ReservationId
): CartEvent

/** The cart's items were bought under the reservation, which leaves the cart empty and reusable. */
data class CartCheckedOut(
    override val id: CartId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reservationId: ReservationId
): CartEvent
