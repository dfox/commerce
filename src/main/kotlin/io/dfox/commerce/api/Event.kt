package io.dfox.commerce.api

import io.dfox.commerce.domain.CartCheckedOut
import io.dfox.commerce.domain.CartCheckoutEnded
import io.dfox.commerce.domain.CartCheckoutStarted
import io.dfox.commerce.domain.CartCreated
import io.dfox.commerce.domain.CartItemAdded
import io.dfox.commerce.domain.CartItemQuantityUpdated
import io.dfox.commerce.domain.CartItemRemoved
import io.dfox.commerce.domain.AuthorizationClosed
import io.dfox.commerce.domain.AuthorizationNotFound
import io.dfox.commerce.domain.InvalidPaymentMethod
import io.dfox.commerce.domain.OrderPlaced
import io.dfox.commerce.domain.PaymentAuthorized
import io.dfox.commerce.domain.PaymentCaptured
import io.dfox.commerce.domain.PaymentDeclined
import io.dfox.commerce.domain.PaymentError
import io.dfox.commerce.domain.PaymentFailed
import io.dfox.commerce.domain.PaymentUnavailable
import io.dfox.commerce.domain.PaymentVoided
import io.dfox.commerce.domain.ProductCreated
import io.dfox.commerce.domain.ProductUpdated
import io.dfox.commerce.domain.StockCommitted
import io.dfox.commerce.domain.StockReceived
import io.dfox.commerce.domain.StockReleased
import io.dfox.commerce.domain.StockRemoved
import io.dfox.commerce.domain.StockReserved
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.Event as DomainEvent

/**
 * A domain event for clients, with any product text in the default language, because this is a
 * diagnostic stream rather than something shown to shoppers. A stable [type] says which one it is, and each holds only the values
 * that it has. The client owns how they're shown, and frontend/src/EventLog.tsx mirrors this.
 */
sealed class Event(val type: String) {
    abstract val sequenceNumber: Int
    abstract val createdAt: Instant

    data class CartCreated(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("CartCreated")

    data class CartItemAdded(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid,
        val quantity: Int
    ): Event("CartItemAdded")

    data class CartItemQuantityUpdated(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid,
        val quantity: Int
    ): Event("CartItemQuantityUpdated")

    data class CartItemRemoved(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid
    ): Event("CartItemRemoved")

    data class CartCheckoutStarted(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reservationId: Uuid
    ): Event("CartCheckoutStarted")

    data class CartCheckoutEnded(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reservationId: Uuid
    ): Event("CartCheckoutEnded")

    data class CartCheckedOut(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reservationId: Uuid
    ): Event("CartCheckedOut")

    data class StockReceived(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int
    ): Event("StockReceived")

    data class StockRemoved(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int
    ): Event("StockRemoved")

    data class StockReserved(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int,
        val reservationId: Uuid
    ): Event("StockReserved")

    /** [reason] is one of CANCELLED, EXPIRED or CART_CHANGED. */
    data class StockReleased(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int,
        val reservationId: Uuid,
        val reason: String
    ): Event("StockReleased")

    data class StockCommitted(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int,
        val reservationId: Uuid
    ): Event("StockCommitted")

    data class OrderPlaced(
        val orderId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val cartId: Uuid,
        val lines: List<OrderLine>,
        val total: Money
    ): Event("OrderPlaced")

    /** [reference] is the checkout that the payment is for */
    data class PaymentAuthorized(
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reference: String,
        val authorizationId: String,
        val amount: Money
    ): Event("PaymentAuthorized")

    data class PaymentCaptured(
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reference: String,
        val authorizationId: String,
        val captureId: String,
        val amount: Money
    ): Event("PaymentCaptured")

    data class PaymentVoided(
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reference: String,
        val authorizationId: String
    ): Event("PaymentVoided")

    /** [error] is a stable code, and [reason] is a domain DeclineReason when a card was declined */
    data class PaymentFailed(
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reference: String?,
        val authorizationId: String?,
        val error: String,
        val reason: String?
    ): Event("PaymentFailed")

    data class ProductCreated(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val sku: String,
        val name: String,
        val description: String,
        val price: Money
    ): Event("ProductCreated")

    data class ProductUpdated(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val name: String,
        val description: String,
        val price: Money
    ): Event("ProductUpdated")
}

fun DomainEvent.toApi(): Event =
    when (this) {
        is CartCreated ->
            Event.CartCreated(id, sequenceNumber, createdAt)
        is CartItemAdded ->
            Event.CartItemAdded(id, sequenceNumber, createdAt, productId, quantity)
        is CartItemQuantityUpdated ->
            Event.CartItemQuantityUpdated(id, sequenceNumber, createdAt, productId, quantity)
        is CartItemRemoved ->
            Event.CartItemRemoved(id, sequenceNumber, createdAt, productId)
        is CartCheckoutStarted ->
            Event.CartCheckoutStarted(id, sequenceNumber, createdAt, reservationId)
        is CartCheckoutEnded ->
            Event.CartCheckoutEnded(id, sequenceNumber, createdAt, reservationId)
        is CartCheckedOut ->
            Event.CartCheckedOut(id, sequenceNumber, createdAt, reservationId)
        is StockReceived ->
            Event.StockReceived(productId, sequenceNumber, createdAt, quantity)
        is StockRemoved ->
            Event.StockRemoved(productId, sequenceNumber, createdAt, quantity)
        is StockReserved ->
            Event.StockReserved(productId, sequenceNumber, createdAt, quantity, reservationId)
        is StockReleased ->
            Event.StockReleased(productId, sequenceNumber, createdAt, quantity, reservationId, reason.name)
        is StockCommitted ->
            Event.StockCommitted(productId, sequenceNumber, createdAt, quantity, reservationId)
        is PaymentAuthorized ->
            Event.PaymentAuthorized(sequenceNumber, createdAt, reference, authorizationId, amount.toApi())
        is PaymentCaptured ->
            Event.PaymentCaptured(sequenceNumber, createdAt, reference, authorizationId, captureId, amount.toApi())
        is PaymentVoided ->
            Event.PaymentVoided(sequenceNumber, createdAt, reference, authorizationId)
        is PaymentFailed ->
            Event.PaymentFailed(sequenceNumber, createdAt, reference, authorizationId, error.code(), (error as? PaymentDeclined)?.reason?.name)
        is OrderPlaced ->
            Event.OrderPlaced(orderId, sequenceNumber, createdAt, cartId, lines.map { it.toApi(emptyList()) }, total.toApi())
        is ProductCreated ->
            translations.defaultText().let { text ->
                Event.ProductCreated(productId, sequenceNumber, createdAt, sku, text.name, text.description, price.toApi())
            }
        is ProductUpdated ->
            translations.defaultText().let { text ->
                Event.ProductUpdated(productId, sequenceNumber, createdAt, text.name, text.description, price.toApi())
            }
    }

private fun PaymentError.code(): String =
    when (this) {
        is PaymentDeclined -> "DECLINED"
        is InvalidPaymentMethod -> "INVALID_PAYMENT_METHOD"
        PaymentUnavailable -> "UNAVAILABLE"
        is AuthorizationNotFound -> "AUTHORIZATION_NOT_FOUND"
        is AuthorizationClosed -> "AUTHORIZATION_CLOSED"
    }
