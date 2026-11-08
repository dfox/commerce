package io.dfox.commerce.domain

import kotlin.time.Instant
import kotlin.uuid.Uuid

sealed interface Event

sealed interface CartEvent : Event {
    val id: Uuid
    val createdAt: Instant
    val sequenceNumber: Int
}

@ConsistentCopyVisibility
data class CartCreated private constructor (
    override val id: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant
): CartEvent {
    constructor(id: Uuid, createdAt: Instant): this(id, 0, createdAt)
}

data class CartItemAdded(
    override val id: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: Uuid,
    val quantity: Int,
): CartEvent

data class CartItemQuantityUpdated(
    override val id: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: Uuid,
    val quantity: Int
): CartEvent

data class CartItemRemoved(
    override val id: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: Uuid
): CartEvent

/** A checkout of the cart started under the reservation, so its items can't change until it ends. */
data class CartCheckoutStarted(
    override val id: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reservationId: Uuid
): CartEvent

/** The checkout ended without a sale, such as by being cancelled or expiring, so the cart can change. */
data class CartCheckoutEnded(
    override val id: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reservationId: Uuid
): CartEvent

/** The cart's items were bought under the reservation, which leaves the cart empty and reusable. */
data class CartCheckedOut(
    override val id: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reservationId: Uuid
): CartEvent

sealed interface CartError

data class InvalidQuantity(val quantity: Int): CartError

data class QuantityLimitExceeded(
    val productId: Uuid,
    val existingQuantity: Int,
    val requestedQuantity: Int
): CartError

data class ItemNotInCart(val productId: Uuid): CartError

/** A checkout holds the cart, so its items can't change until that checkout ends */
data class CheckoutInProgress(val reservationId: Uuid): CartError

/** The cart isn't held by the checkout, so that checkout can't buy or end it */
data class NotCheckingOut(val reservationId: Uuid): CartError