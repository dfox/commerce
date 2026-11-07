package io.dfox.commerce.api

import io.dfox.commerce.domain.CartCheckedOut
import io.dfox.commerce.domain.CartCreated
import io.dfox.commerce.domain.CartItemAdded
import io.dfox.commerce.domain.CartItemQuantityUpdated
import io.dfox.commerce.domain.CartItemRemoved
import io.dfox.commerce.domain.OrderPlaced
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
