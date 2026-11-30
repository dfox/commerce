package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.showcase.ShowcaseCreated
import io.dfox.commerce.domain.catalog.family.ProductFamilyAttributesChanged
import io.dfox.commerce.domain.catalog.family.ProductFamilyCreated
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyProductAdded
import io.dfox.commerce.domain.catalog.family.ProductFamilyProductRemoved
import io.dfox.commerce.domain.catalog.family.ProductFamilyTextUpdated
import io.dfox.commerce.domain.catalog.family.ProductFamilyValuesChanged
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductAdded
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductRemoved
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductsReordered
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutCompleted
import io.dfox.commerce.domain.sales.checkout.CheckoutCompletionAbandoned
import io.dfox.commerce.domain.sales.checkout.CheckoutCompletionBegan
import io.dfox.commerce.domain.sales.checkout.CheckoutEnded
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutStarted
import io.dfox.commerce.domain.sales.cart.CartCheckedOut
import io.dfox.commerce.domain.sales.cart.CartExpired
import io.dfox.commerce.domain.sales.cart.CartCheckoutEnded
import io.dfox.commerce.domain.sales.cart.CartCheckoutStarted
import io.dfox.commerce.domain.sales.cart.CartCreated
import io.dfox.commerce.domain.sales.cart.CartItemAdded
import io.dfox.commerce.domain.sales.cart.CartItemProductVersionChanged
import io.dfox.commerce.domain.sales.cart.CartItemQuantityUpdated
import io.dfox.commerce.domain.sales.cart.CartItemRemoved
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.sales.order.OrderPlaced
import io.dfox.commerce.domain.sales.order.ReturnRefundFailed
import io.dfox.commerce.domain.sales.order.ReturnRefunded
import io.dfox.commerce.domain.sales.order.ReturnRestocked
import io.dfox.commerce.domain.sales.order.ReturnStarted
import io.dfox.commerce.domain.payments.CaptureNotFound
import io.dfox.commerce.domain.payments.PaymentRefunded
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.domain.inventory.StockReturned
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.PaymentVoided
import io.dfox.commerce.domain.catalog.product.ProductCreated
import io.dfox.commerce.domain.catalog.product.ProductUpdated
import io.dfox.commerce.domain.catalog.product.ProductJoinedFamily
import io.dfox.commerce.domain.catalog.product.ProductPhotoAdded
import io.dfox.commerce.domain.catalog.product.ProductPhotoRemoved
import io.dfox.commerce.domain.catalog.product.ProductPhotosReordered
import io.dfox.commerce.domain.inventory.StockCommitted
import io.dfox.commerce.domain.inventory.StockReceived
import io.dfox.commerce.domain.inventory.StockReleased
import io.dfox.commerce.domain.inventory.StockRemoved
import io.dfox.commerce.domain.inventory.StockReserved
import io.dfox.commerce.domain.inventory.StockPinned
import io.dfox.commerce.domain.inventory.StockUnpinned
import io.dfox.commerce.domain.catalog.attribute.AttributeCreated
import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.attribute.AttributeRenamed
import io.dfox.commerce.domain.inventory.ReservationCommitted
import io.dfox.commerce.domain.inventory.ReservationEvent
import io.dfox.commerce.domain.inventory.ReservationHeld
import io.dfox.commerce.domain.inventory.ReservationPinned
import io.dfox.commerce.domain.inventory.ReservationReleased
import io.dfox.commerce.domain.inventory.ReservationRequested
import io.dfox.commerce.domain.inventory.ReservationUnpinned
import io.dfox.commerce.service.backoffice.EntityEvent
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * A domain event for clients, with any product text in the default language, because this is a
 * diagnostic stream rather than something shown to shoppers. A stable [type] says which one it is, and each holds only the values
 * that it has. The client owns how they're shown, and frontend/src/events/EventLog.tsx mirrors this.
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
        val productVersion: Int,
        val quantity: Int
    ): Event("CartItemAdded")

    data class CartItemQuantityUpdated(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid,
        val quantity: Int
    ): Event("CartItemQuantityUpdated")

    data class CartItemProductVersionChanged(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid,
        val productVersion: Int
    ): Event("CartItemProductVersionChanged")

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
        val checkoutId: Uuid
    ): Event("CartCheckoutStarted")

    data class CartCheckoutEnded(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val checkoutId: Uuid
    ): Event("CartCheckoutEnded")

    data class CartCheckedOut(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val checkoutId: Uuid
    ): Event("CartCheckedOut")

    data class CartExpired(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("CartExpired")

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

    /** [expiresAt] is when the hold runs out unless it's pinned */
    data class StockReserved(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int,
        val reservationId: Uuid,
        val expiresAt: Instant
    ): Event("StockReserved")

    data class StockPinned(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int,
        val reservationId: Uuid
    ): Event("StockPinned")

    data class StockUnpinned(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int,
        val reservationId: Uuid
    ): Event("StockUnpinned")

    /** [reason] is REQUESTED or EXPIRED */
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

    data class CheckoutStarted(
        val checkoutId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val cartId: Uuid,
        val reservationId: Uuid,
        val total: Money,
        val expiresAt: Instant
    ): Event("CheckoutStarted")

    data class CheckoutCompletionBegan(
        val checkoutId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("CheckoutCompletionBegan")

    data class CheckoutCompletionAbandoned(
        val checkoutId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("CheckoutCompletionAbandoned")

    data class CheckoutCompleted(
        val checkoutId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("CheckoutCompleted")

    /** [reason] is CANCELLED, EXPIRED or CART_CHANGED */
    data class CheckoutEnded(
        val checkoutId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reason: String
    ): Event("CheckoutEnded")

    data class ReturnStarted(
        val orderId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val returnId: Uuid,
        val lines: List<ReturnLine>,
        val amount: Money
    ): Event("ReturnStarted")

    data class ReturnRestocked(
        val orderId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val returnId: Uuid
    ): Event("ReturnRestocked")

    data class ReturnRefunded(
        val orderId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val returnId: Uuid,
        val refundId: String,
        val amount: Money
    ): Event("ReturnRefunded")

    data class ReturnRefundFailed(
        val orderId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val returnId: Uuid
    ): Event("ReturnRefundFailed")

    data class StockReturned(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int,
        val restockId: Uuid
    ): Event("StockReturned")

    data class PaymentRefunded(
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reference: String,
        val captureId: String,
        val refundId: String,
        val amount: Money
    ): Event("PaymentRefunded")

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

    data class ProductPhotoAdded(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val photoId: Uuid
    ): Event("ProductPhotoAdded")

    data class ProductPhotoRemoved(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val photoId: Uuid
    ): Event("ProductPhotoRemoved")

    /** [photos] are every one of the product's photos, in their new order */
    data class ProductPhotosReordered(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val photos: List<Uuid>
    ): Event("ProductPhotosReordered")

    /** [attributes] are each of its attributes' values after the change, by the attribute's ID */
    data class ProductJoinedFamily(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val familyId: Uuid,
        val attributes: Map<Uuid, List<String>>
    ): Event("ProductJoinedFamily")

    // Attribute and reservation events aren't on the stream, only in an entity's log
    data class AttributeCreated(
        val attributeId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val name: String
    ): Event("AttributeCreated")

    data class AttributeRenamed(
        val attributeId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val name: String
    ): Event("AttributeRenamed")

    // Like an attribute's, a family's events are only in its entity's log
    /** [attributes] are what its products will differ by */
    data class ProductFamilyCreated(
        val familyId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val name: String,
        val description: String,
        val attributes: List<Uuid>
    ): Event("ProductFamilyCreated")

    data class ProductFamilyTextUpdated(
        val familyId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val name: String,
        val description: String
    ): Event("ProductFamilyTextUpdated")

    /** [values] are the product's value for each attribute, by the attribute's ID */
    data class ProductFamilyProductAdded(
        val familyId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid,
        val values: Map<Uuid, String>
    ): Event("ProductFamilyProductAdded")

    /** [values] are the product's new ones, as in [ProductFamilyProductAdded] */
    data class ProductFamilyValuesChanged(
        val familyId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid,
        val values: Map<Uuid, String>
    ): Event("ProductFamilyValuesChanged")

    /** [products] are every one of the family's, with their values for [attributes] */
    data class ProductFamilyAttributesChanged(
        val familyId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val attributes: List<Uuid>,
        val products: List<EntityVersion.ProductFamily.FamilyProduct>
    ): Event("ProductFamilyAttributesChanged")

    data class ProductFamilyProductRemoved(
        val familyId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid
    ): Event("ProductFamilyProductRemoved")

    // Like an attribute's, a showcase's events are only in its entity's log
    /** [products] are the ones it starts with, in the order they show */
    data class ShowcaseCreated(
        val showcaseId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val name: String,
        val products: List<Uuid>
    ): Event("ShowcaseCreated")

    data class ShowcaseProductAdded(
        val showcaseId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid
    ): Event("ShowcaseProductAdded")

    data class ShowcaseProductRemoved(
        val showcaseId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid
    ): Event("ShowcaseProductRemoved")

    /** [products] are every one of the showcase's products, in their new order */
    data class ShowcaseProductsReordered(
        val showcaseId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val products: List<Uuid>
    ): Event("ShowcaseProductsReordered")

    /** [holder] is whatever the caller chose, such as a cart's ID */
    data class ReservationRequested(
        val reservationId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val holder: String,
        val lines: List<ReservationLine>,
        val expiresAt: Instant
    ): Event("ReservationRequested")

    data class ReservationHeld(
        val reservationId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("ReservationHeld")

    data class ReservationPinned(
        val reservationId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("ReservationPinned")

    data class ReservationUnpinned(
        val reservationId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("ReservationUnpinned")

    data class ReservationCommitted(
        val reservationId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("ReservationCommitted")

    /** [reason] is REQUESTED or EXPIRED */
    data class ReservationReleased(
        val reservationId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reason: String
    ): Event("ReservationReleased")
}

// Each family is mapped on its own, which keeps every mapping exhaustive, because only each
// family is sealed
fun CartEvent.toApi(): Event =
    when (this) {
        is CartCreated ->
            Event.CartCreated(id.value, sequenceNumber, createdAt)
        is CartItemAdded ->
            Event.CartItemAdded(
                cartId = id.value,
                sequenceNumber,
                createdAt,
                productId = productId.value,
                productVersion,
                quantity
            )
        is CartItemQuantityUpdated ->
            Event.CartItemQuantityUpdated(
                cartId = id.value,
                sequenceNumber,
                createdAt,
                productId = productId.value,
                quantity
            )
        is CartItemProductVersionChanged ->
            Event.CartItemProductVersionChanged(
                cartId = id.value,
                sequenceNumber,
                createdAt,
                productId = productId.value,
                productVersion
            )
        is CartItemRemoved ->
            Event.CartItemRemoved(
                cartId = id.value,
                sequenceNumber,
                createdAt,
                productId = productId.value
            )
        is CartCheckoutStarted ->
            Event.CartCheckoutStarted(
                cartId = id.value,
                sequenceNumber,
                createdAt,
                checkoutId = checkoutId.value
            )
        is CartCheckoutEnded ->
            Event.CartCheckoutEnded(
                cartId = id.value,
                sequenceNumber,
                createdAt,
                checkoutId = checkoutId.value
            )
        is CartCheckedOut ->
            Event.CartCheckedOut(
                cartId = id.value,
                sequenceNumber,
                createdAt,
                checkoutId = checkoutId.value
            )
        is CartExpired ->
            Event.CartExpired(
                cartId = id.value,
                sequenceNumber,
                createdAt
            )
    }

fun InventoryEvent.toApi(): Event =
    when (this) {
        is StockReceived ->
            Event.StockReceived(
                productId = productId.value,
                sequenceNumber,
                createdAt,
                quantity
            )
        is StockRemoved ->
            Event.StockRemoved(
                productId = productId.value,
                sequenceNumber,
                createdAt,
                quantity
            )
        is StockReserved ->
            Event.StockReserved(
                productId = productId.value,
                sequenceNumber,
                createdAt,
                quantity,
                reservationId = reservationId.value,
                expiresAt
            )
        is StockPinned ->
            Event.StockPinned(
                productId = productId.value,
                sequenceNumber,
                createdAt,
                quantity,
                reservationId = reservationId.value
            )
        is StockUnpinned ->
            Event.StockUnpinned(
                productId = productId.value,
                sequenceNumber,
                createdAt,
                quantity,
                reservationId = reservationId.value
            )
        is StockReleased ->
            Event.StockReleased(
                productId = productId.value,
                sequenceNumber,
                createdAt,
                quantity,
                reservationId = reservationId.value,
                reason = reason.name
            )
        is StockCommitted ->
            Event.StockCommitted(
                productId = productId.value,
                sequenceNumber,
                createdAt,
                quantity,
                reservationId = reservationId.value
            )
        is StockReturned ->
            Event.StockReturned(
                productId = productId.value,
                sequenceNumber,
                createdAt,
                quantity,
                restockId = restockId.value
            )
    }

fun CheckoutEvent.toApi(): Event =
    when (this) {
        is CheckoutStarted ->
            Event.CheckoutStarted(
                checkoutId = checkoutId.value,
                sequenceNumber,
                createdAt,
                cartId = cartId.value,
                reservationId = reservationId.value,
                total = total.toApi(),
                expiresAt
            )
        is CheckoutCompletionBegan ->
            Event.CheckoutCompletionBegan(checkoutId = checkoutId.value, sequenceNumber, createdAt)
        is CheckoutCompletionAbandoned ->
            Event.CheckoutCompletionAbandoned(checkoutId = checkoutId.value, sequenceNumber, createdAt)
        is CheckoutCompleted ->
            Event.CheckoutCompleted(checkoutId = checkoutId.value, sequenceNumber, createdAt)
        is CheckoutEnded ->
            Event.CheckoutEnded(checkoutId = checkoutId.value, sequenceNumber, createdAt, reason = reason.name)
    }

fun ProductEvent.toApi(): Event =
    when (this) {
        is ProductCreated ->
            translations.defaultText().let { text ->
                Event.ProductCreated(
                    productId = productId.value,
                    sequenceNumber,
                    createdAt,
                    sku = sku.value,
                    name = text.name,
                    description = text.description,
                    price = price.toApi()
                )
            }
        is ProductUpdated ->
            translations.defaultText().let { text ->
                Event.ProductUpdated(
                    productId = productId.value,
                    sequenceNumber,
                    createdAt,
                    name = text.name,
                    description = text.description,
                    price = price.toApi()
                )
            }
        is ProductPhotoAdded ->
            Event.ProductPhotoAdded(productId = productId.value, sequenceNumber, createdAt, photoId = photoId.value)
        is ProductPhotoRemoved ->
            Event.ProductPhotoRemoved(productId = productId.value, sequenceNumber, createdAt, photoId = photoId.value)
        is ProductPhotosReordered ->
            Event.ProductPhotosReordered(productId = productId.value, sequenceNumber, createdAt, photos = photos.map { it.value })
        is ProductJoinedFamily ->
            Event.ProductJoinedFamily(
                productId = productId.value,
                sequenceNumber,
                createdAt,
                familyId = familyId.value,
                attributes = attributes.toInput().mapKeys { (attributeId, _) -> attributeId.value }
            )
    }

fun OrderEvent.toApi(): Event =
    when (this) {
        is OrderPlaced ->
            Event.OrderPlaced(
                orderId = orderId.value,
                sequenceNumber,
                createdAt,
                cartId = cartId.value,
                // Nothing has come back when an order is placed
                lines = lines.map { line -> line.toApi(emptyList(), returnable = line.quantity) },
                total = total.toApi()
            )
        is ReturnStarted ->
            Event.ReturnStarted(
                orderId = orderId.value,
                sequenceNumber,
                createdAt,
                returnId = returnId.value,
                lines = lines.map { it.toApi() },
                amount = amount.toApi()
            )
        is ReturnRestocked ->
            Event.ReturnRestocked(
                orderId = orderId.value,
                sequenceNumber,
                createdAt,
                returnId = returnId.value
            )
        is ReturnRefunded ->
            Event.ReturnRefunded(
                orderId = orderId.value,
                sequenceNumber,
                createdAt,
                returnId = returnId.value,
                refundId,
                amount = amount.toApi()
            )
        is ReturnRefundFailed ->
            Event.ReturnRefundFailed(
                orderId = orderId.value,
                sequenceNumber,
                createdAt,
                returnId = returnId.value
            )
    }

fun PaymentEvent.toApi(): Event =
    when (this) {
        is PaymentAuthorized ->
            Event.PaymentAuthorized(
                sequenceNumber,
                createdAt,
                reference,
                authorizationId,
                amount = amount.toApi()
            )
        is PaymentCaptured ->
            Event.PaymentCaptured(
                sequenceNumber,
                createdAt,
                reference,
                authorizationId,
                captureId,
                amount = amount.toApi()
            )
        is PaymentVoided ->
            Event.PaymentVoided(
                sequenceNumber,
                createdAt,
                reference,
                authorizationId
            )
        is PaymentRefunded ->
            Event.PaymentRefunded(
                sequenceNumber,
                createdAt,
                reference,
                captureId,
                refundId,
                amount = amount.toApi()
            )
        is PaymentFailed ->
            Event.PaymentFailed(
                sequenceNumber,
                createdAt,
                reference,
                authorizationId,
                error = error.code(),
                reason = (error as? PaymentDeclined)?.reason?.name
            )
    }

private fun PaymentError.code(): String =
    when (this) {
        is PaymentDeclined -> "DECLINED"
        is InvalidPaymentMethod -> "INVALID_PAYMENT_METHOD"
        PaymentUnavailable -> "UNAVAILABLE"
        is AuthorizationNotFound -> "AUTHORIZATION_NOT_FOUND"
        is AuthorizationClosed -> "AUTHORIZATION_CLOSED"
        is CaptureNotFound -> "CAPTURE_NOT_FOUND"
        is RefundExceedsCapture -> "REFUND_EXCEEDS_CAPTURE"
        is RefundRefused -> "REFUND_REFUSED"
    }

fun AttributeEvent.toApi(): Event =
    when (this) {
        is AttributeCreated ->
            Event.AttributeCreated(attributeId = attributeId.value, sequenceNumber, createdAt, name = names.defaultName())
        is AttributeRenamed ->
            Event.AttributeRenamed(attributeId = attributeId.value, sequenceNumber, createdAt, name = names.defaultName())
    }

fun ProductFamilyEvent.toApi(): Event =
    when (this) {
        is ProductFamilyCreated ->
            translations.defaultText().let { text ->
                Event.ProductFamilyCreated(
                    familyId = familyId.value,
                    sequenceNumber,
                    createdAt,
                    name = text.name,
                    description = text.description,
                    attributes = attributes.map { it.value }
                )
            }
        is ProductFamilyTextUpdated ->
            translations.defaultText().let { text ->
                Event.ProductFamilyTextUpdated(
                    familyId = familyId.value,
                    sequenceNumber,
                    createdAt,
                    name = text.name,
                    description = text.description
                )
            }
        is ProductFamilyProductAdded ->
            Event.ProductFamilyProductAdded(
                familyId = familyId.value,
                sequenceNumber,
                createdAt,
                productId = productId.value,
                values = values.toApi()
            )
        is ProductFamilyValuesChanged ->
            Event.ProductFamilyValuesChanged(
                familyId = familyId.value,
                sequenceNumber,
                createdAt,
                productId = productId.value,
                values = values.toApi()
            )
        is ProductFamilyAttributesChanged ->
            Event.ProductFamilyAttributesChanged(
                familyId = familyId.value,
                sequenceNumber,
                createdAt,
                attributes = attributes.map { it.value },
                products = products.map { EntityVersion.ProductFamily.FamilyProduct(it.productId.value, it.values.toApi()) }
            )
        is ProductFamilyProductRemoved ->
            Event.ProductFamilyProductRemoved(familyId = familyId.value, sequenceNumber, createdAt, productId = productId.value)
    }

/** Each value, by its attribute's ID */
internal fun VariantValues.toApi(): Map<Uuid, String> =
    byAttribute.entries.associate { (attributeId, value) -> attributeId.value to value.value }

fun ShowcaseEvent.toApi(): Event =
    when (this) {
        is ShowcaseCreated ->
            Event.ShowcaseCreated(showcaseId = showcaseId.value, sequenceNumber, createdAt, name = name.value, products = products.map { it.value })
        is ShowcaseProductAdded ->
            Event.ShowcaseProductAdded(showcaseId = showcaseId.value, sequenceNumber, createdAt, productId = productId.value)
        is ShowcaseProductRemoved ->
            Event.ShowcaseProductRemoved(showcaseId = showcaseId.value, sequenceNumber, createdAt, productId = productId.value)
        is ShowcaseProductsReordered ->
            Event.ShowcaseProductsReordered(showcaseId = showcaseId.value, sequenceNumber, createdAt, products = products.map { it.value })
    }

fun ReservationEvent.toApi(): Event =
    when (this) {
        is ReservationRequested ->
            Event.ReservationRequested(
                reservationId = reservationId.value,
                sequenceNumber,
                createdAt,
                holder,
                lines = lines.map { it.toApi() },
                expiresAt
            )
        is ReservationHeld -> Event.ReservationHeld(reservationId = reservationId.value, sequenceNumber, createdAt)
        is ReservationPinned -> Event.ReservationPinned(reservationId = reservationId.value, sequenceNumber, createdAt)
        is ReservationUnpinned -> Event.ReservationUnpinned(reservationId = reservationId.value, sequenceNumber, createdAt)
        is ReservationCommitted -> Event.ReservationCommitted(reservationId = reservationId.value, sequenceNumber, createdAt)
        is ReservationReleased ->
            Event.ReservationReleased(reservationId = reservationId.value, sequenceNumber, createdAt, reason = reason.name)
    }

fun EntityEvent.toApi(): Event =
    when (this) {
        is EntityEvent.Product -> event.toApi()
        is EntityEvent.Attribute -> event.toApi()
        is EntityEvent.ProductFamily -> event.toApi()
        is EntityEvent.Showcase -> event.toApi()
        is EntityEvent.Cart -> event.toApi()
        is EntityEvent.Checkout -> event.toApi()
        is EntityEvent.Order -> event.toApi()
        is EntityEvent.Reservation -> event.toApi()
    }
