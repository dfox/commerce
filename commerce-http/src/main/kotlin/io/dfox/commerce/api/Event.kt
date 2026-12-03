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
import io.dfox.commerce.domain.sales.cart.CartItemsMerged
import io.dfox.commerce.domain.sales.cart.CartMerged
import io.dfox.commerce.domain.sales.cart.CartOwnerChanged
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
 * diagnostic stream rather than something shown to shoppers. Each holds only the values that it
 * has. The client owns how they're shown, and frontend/src/events/types.ts mirrors this.
 *
 * @property type a stable name for which event it is
 */
sealed class Event(val type: String) {
    /** Where it comes among the events about the same thing */
    abstract val sequenceNumber: Int
    /** When it happened */
    abstract val createdAt: Instant

    /**
     * A cart was made, empty.
     *
     * @property cartId the cart
     */
    data class CartCreated(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("CartCreated")

    /**
     * A product was put in the cart.
     *
     * @property cartId the cart
     * @property productId the product
     * @property productVersion the product's version when it was added, so the cart can show what's
     * changed since
     * @property quantity how many
     */
    data class CartItemAdded(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid,
        val productVersion: Int,
        val quantity: Int
    ): Event("CartItemAdded")

    /**
     * An item's quantity changed, by the shopper setting it or adding more of the product.
     *
     * @property cartId the cart
     * @property productId the item's product
     * @property quantity how many it holds now
     */
    data class CartItemQuantityUpdated(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid,
        val quantity: Int
    ): Event("CartItemQuantityUpdated")

    /**
     * The shopper saw what changed in an item's product, so only changes made after this are shown.
     *
     * @property cartId the cart
     * @property productId the item's product
     * @property productVersion the version the item records now
     */
    data class CartItemProductVersionChanged(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid,
        val productVersion: Int
    ): Event("CartItemProductVersionChanged")

    /**
     * A product was taken out of the cart.
     *
     * @property cartId the cart
     * @property productId the product
     */
    data class CartItemRemoved(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid
    ): Event("CartItemRemoved")

    /**
     * A checkout of the cart started, so its items can't change until it ends.
     *
     * @property cartId the cart
     * @property checkoutId the checkout
     */
    data class CartCheckoutStarted(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val checkoutId: Uuid
    ): Event("CartCheckoutStarted")

    /**
     * The cart's checkout ended without a sale, such as by being cancelled or expiring, so the cart
     * can change again.
     *
     * @property cartId the cart
     * @property checkoutId the checkout
     */
    data class CartCheckoutEnded(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val checkoutId: Uuid
    ): Event("CartCheckoutEnded")

    /**
     * The cart's checkout bought its items, which leaves the cart empty and ready to use again.
     *
     * @property cartId the cart
     * @property checkoutId the checkout
     */
    data class CartCheckedOut(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val checkoutId: Uuid
    ): Event("CartCheckedOut")

    /**
     * No one changed the cart for long enough that it was removed, and its ID can't be used again.
     *
     * @property cartId the cart
     */
    data class CartExpired(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("CartExpired")

    /**
     * The cart moved to another shopper, as when an anonymous shopper signed in. Who the shoppers
     * are isn't sent, as it isn't for a new cart.
     *
     * @property cartId the cart
     */
    data class CartOwnerChanged(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("CartOwnerChanged")

    /**
     * Another of the shopper's carts was merged into this one.
     *
     * @property cartId the cart
     * @property fromCartId the cart whose items these were
     * @property items each product the merge added to, with how many the cart holds of it now
     */
    data class CartItemsMerged(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val fromCartId: Uuid,
        val items: List<MergedItem>
    ): Event("CartItemsMerged")

    /**
     * A product a merge added to.
     *
     * @property productId the product
     * @property quantity how many the cart holds of it now
     */
    data class MergedItem(val productId: Uuid, val quantity: Int)

    /**
     * The cart's items were merged into another of its shopper's carts, so it was removed.
     *
     * @property cartId the cart
     * @property intoCartId the cart its items went to
     */
    data class CartMerged(
        val cartId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val intoCartId: Uuid
    ): Event("CartMerged")

    /**
     * Stock arrived, such as a delivery.
     *
     * @property productId the product
     * @property quantity how many
     */
    data class StockReceived(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int
    ): Event("StockReceived")

    /**
     * Stock left the business without being sold, such as a correction after a count.
     *
     * @property productId the product
     * @property quantity how many
     */
    data class StockRemoved(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int
    ): Event("StockRemoved")

    /**
     * Stock is held for a reservation.
     *
     * @property productId the product
     * @property quantity how many
     * @property reservationId the reservation
     * @property expiresAt when the hold runs out, unless it's pinned
     */
    data class StockReserved(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int,
        val reservationId: Uuid,
        val expiresAt: Instant
    ): Event("StockReserved")

    /**
     * A reservation's hold stops running out, because its holder is buying it.
     *
     * @property productId the product
     * @property quantity how many
     * @property reservationId the reservation
     */
    data class StockPinned(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int,
        val reservationId: Uuid
    ): Event("StockPinned")

    /**
     * A reservation's hold can run out again, such as after a payment that didn't go through.
     *
     * @property productId the product
     * @property quantity how many
     * @property reservationId the reservation
     */
    data class StockUnpinned(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int,
        val reservationId: Uuid
    ): Event("StockUnpinned")

    /**
     * A reservation's hold was given back.
     *
     * @property productId the product
     * @property quantity how many
     * @property reservationId the reservation
     * @property reason REQUESTED or EXPIRED
     */
    data class StockReleased(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int,
        val reservationId: Uuid,
        val reason: String
    ): Event("StockReleased")

    /**
     * A reservation's pinned hold was sold, so its stock has left.
     *
     * @property productId the product
     * @property quantity how many
     * @property reservationId the reservation
     */
    data class StockCommitted(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int,
        val reservationId: Uuid
    ): Event("StockCommitted")

    /**
     * An order was placed, for a checkout that was paid for.
     *
     * @property orderId the order
     * @property cartId the cart it was bought from
     * @property lines what was bought
     * @property total what the shopper paid
     */
    data class OrderPlaced(
        val orderId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val cartId: Uuid,
        val lines: List<OrderLine>,
        val total: Money
    ): Event("OrderPlaced")

    /**
     * A checkout of a cart started, with its stock held and its prices fixed.
     *
     * @property checkoutId the checkout
     * @property cartId the cart
     * @property reservationId the reservation that holds its stock
     * @property total what the shopper pays
     * @property expiresAt when it runs out
     */
    data class CheckoutStarted(
        val checkoutId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val cartId: Uuid,
        val reservationId: Uuid,
        val total: Money,
        val expiresAt: Instant
    ): Event("CheckoutStarted")

    /**
     * Paying for the checkout began, so it can't expire or be cancelled until that's over.
     *
     * @property checkoutId the checkout
     */
    data class CheckoutCompletionBegan(
        val checkoutId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("CheckoutCompletionBegan")

    /**
     * The payment didn't go through, so the checkout is active again.
     *
     * @property checkoutId the checkout
     */
    data class CheckoutCompletionAbandoned(
        val checkoutId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("CheckoutCompletionAbandoned")

    /**
     * The checkout's items were bought, so its held stock is sold.
     *
     * @property checkoutId the checkout
     */
    data class CheckoutCompleted(
        val checkoutId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("CheckoutCompleted")

    /**
     * The checkout ended without a sale.
     *
     * @property checkoutId the checkout
     * @property reason CANCELLED, EXPIRED or CART_CHANGED
     */
    data class CheckoutEnded(
        val checkoutId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reason: String
    ): Event("CheckoutEnded")

    /**
     * The order accepted a return.
     *
     * @property orderId the order
     * @property returnId the return
     * @property lines what's coming back, at the prices the order paid
     * @property amount what the return is worth
     */
    data class ReturnStarted(
        val orderId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val returnId: Uuid,
        val lines: List<ReturnLine>,
        val amount: Money
    ): Event("ReturnStarted")

    /**
     * A return's items are back in stock, so its money should go back to the card.
     *
     * @property orderId the order
     * @property returnId the return
     */
    data class ReturnRestocked(
        val orderId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val returnId: Uuid
    ): Event("ReturnRestocked")

    /**
     * A return's money went back to the card.
     *
     * @property orderId the order
     * @property returnId the return
     * @property refundId the payment processor's ID for the refund
     * @property amount how much
     */
    data class ReturnRefunded(
        val orderId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val returnId: Uuid,
        val refundId: String,
        val amount: Money
    ): Event("ReturnRefunded")

    /**
     * The payment processor refused a return's refund for good, so a person has to sort it out.
     *
     * @property orderId the order
     * @property returnId the return
     */
    data class ReturnRefundFailed(
        val orderId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val returnId: Uuid
    ): Event("ReturnRefundFailed")

    /**
     * Stock came back, such as from a customer's return, so it's back on hand.
     *
     * @property productId the product
     * @property quantity how many
     * @property restockId the name it came back under, so it can't come back twice
     */
    data class StockReturned(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val quantity: Int,
        val restockId: Uuid
    ): Event("StockReturned")

    /**
     * Money went back to the card, out of what a capture took.
     *
     * @property reference the caller's name for the refund
     * @property captureId the capture it came out of
     * @property refundId the processor's ID for the refund
     * @property amount how much
     */
    data class PaymentRefunded(
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reference: String,
        val captureId: String,
        val refundId: String,
        val amount: Money
    ): Event("PaymentRefunded")

    /**
     * Money is held on the shopper's card.
     *
     * @property reference the checkout that the payment is for
     * @property authorizationId the processor's ID for the hold
     * @property amount how much
     */
    data class PaymentAuthorized(
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reference: String,
        val authorizationId: String,
        val amount: Money
    ): Event("PaymentAuthorized")

    /**
     * Money held on the card was taken.
     *
     * @property reference the checkout that the payment is for
     * @property authorizationId the hold it was taken from
     * @property captureId the processor's ID for what was taken
     * @property amount how much
     */
    data class PaymentCaptured(
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reference: String,
        val authorizationId: String,
        val captureId: String,
        val amount: Money
    ): Event("PaymentCaptured")

    /**
     * Money held on the card was let go, without being taken.
     *
     * @property reference the checkout that the payment is for
     * @property authorizationId the hold that was let go
     */
    data class PaymentVoided(
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reference: String,
        val authorizationId: String
    ): Event("PaymentVoided")

    /**
     * The processor refused a call, or couldn't complete it.
     *
     * @property reference the checkout that the payment is for, or null if the call didn't name an
     * authorization that exists, and wasn't one
     * @property authorizationId the authorization the call was about, or null if it isn't known
     * @property error why, as a stable code: DECLINED, INVALID_PAYMENT_METHOD, UNAVAILABLE,
     * AUTHORIZATION_NOT_FOUND, AUTHORIZATION_CLOSED, CAPTURE_NOT_FOUND, REFUND_EXCEEDS_CAPTURE or
     * REFUND_REFUSED
     * @property reason the [DeclineReason][io.dfox.commerce.domain.payments.DeclineReason] when a card
     * was declined, or null otherwise
     */
    data class PaymentFailed(
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reference: String?,
        val authorizationId: String?,
        val error: String,
        val reason: String?
    ): Event("PaymentFailed")

    /**
     * A product was made.
     *
     * @property productId the product
     * @property sku the code the shop knows it by
     * @property name its name, in the default language
     * @property description its description, in the default language
     * @property price what it costs
     */
    data class ProductCreated(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val sku: String,
        val name: String,
        val description: String,
        val price: Money
    ): Event("ProductCreated")

    /**
     * A product's text, attributes or price changed.
     *
     * @property productId the product
     * @property name its name after the change, in the default language
     * @property description its description after the change, in the default language
     * @property price its price after the change
     */
    data class ProductUpdated(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val name: String,
        val description: String,
        val price: Money
    ): Event("ProductUpdated")

    /**
     * A photo shows after the product's other photos.
     *
     * @property productId the product
     * @property photoId the photo
     */
    data class ProductPhotoAdded(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val photoId: Uuid
    ): Event("ProductPhotoAdded")

    /**
     * A photo no longer shows with the product, though its file is kept, for earlier versions.
     *
     * @property productId the product
     * @property photoId the photo
     */
    data class ProductPhotoRemoved(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val photoId: Uuid
    ): Event("ProductPhotoRemoved")

    /**
     * The product's photos were put in a new order.
     *
     * @property productId the product
     * @property photos every one of the product's photos, in their new order
     */
    data class ProductPhotosReordered(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val photos: List<Uuid>
    ): Event("ProductPhotosReordered")

    /**
     * The product joined a family, which it stays in.
     *
     * @property productId the product
     * @property familyId the family
     * @property attributes each of its attributes' values after the change, by the attribute's ID
     */
    data class ProductJoinedFamily(
        val productId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val familyId: Uuid,
        val attributes: Map<Uuid, List<String>>
    ): Event("ProductJoinedFamily")

    // Attribute and reservation events aren't on the stream, only in an entity's log
    /**
     * An attribute was made.
     *
     * @property attributeId the attribute
     * @property name its name, in the default language
     */
    data class AttributeCreated(
        val attributeId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val name: String
    ): Event("AttributeCreated")

    /**
     * An attribute's names changed.
     *
     * @property attributeId the attribute
     * @property name its new name, in the default language
     */
    data class AttributeRenamed(
        val attributeId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val name: String
    ): Event("AttributeRenamed")

    // Like an attribute's, a family's events are only in its entity's log
    /**
     * A family was made, with no products.
     *
     * @property familyId the family
     * @property name its name, in the default language
     * @property description its description, in the default language
     * @property attributes what its products will differ by, in the order a shopper chooses them
     */
    data class ProductFamilyCreated(
        val familyId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val name: String,
        val description: String,
        val attributes: List<Uuid>
    ): Event("ProductFamilyCreated")

    /**
     * The family's text changed.
     *
     * @property familyId the family
     * @property name its new name, in the default language
     * @property description its new description, in the default language
     */
    data class ProductFamilyTextUpdated(
        val familyId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val name: String,
        val description: String
    ): Event("ProductFamilyTextUpdated")

    /**
     * The family lists a product after its other products.
     *
     * @property familyId the family
     * @property productId the product
     * @property values the product's value for each attribute, by the attribute's ID
     */
    data class ProductFamilyProductAdded(
        val familyId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid,
        val values: Map<Uuid, String>
    ): Event("ProductFamilyProductAdded")

    /**
     * One of the family's products has other values.
     *
     * @property familyId the family
     * @property productId the product
     * @property values its new values, as in [ProductFamilyProductAdded]
     */
    data class ProductFamilyValuesChanged(
        val familyId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid,
        val values: Map<Uuid, String>
    ): Event("ProductFamilyValuesChanged")

    /**
     * The family's products differ by other attributes.
     *
     * @property familyId the family
     * @property attributes what they differ by now, in the order a shopper chooses them
     * @property products every one of the family's products, with their values for [attributes]
     */
    data class ProductFamilyAttributesChanged(
        val familyId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val attributes: List<Uuid>,
        val products: List<EntityVersion.ProductFamily.FamilyProduct>
    ): Event("ProductFamilyAttributesChanged")

    /**
     * The family no longer lists a product, so another product can have its values.
     *
     * @property familyId the family
     * @property productId the product
     */
    data class ProductFamilyProductRemoved(
        val familyId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid
    ): Event("ProductFamilyProductRemoved")

    // Like an attribute's, a showcase's events are only in its entity's log
    /**
     * A showcase was made.
     *
     * @property showcaseId the showcase
     * @property name what it's found by
     * @property products the products it starts with, in the order they show, which can be none
     */
    data class ShowcaseCreated(
        val showcaseId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val name: String,
        val products: List<Uuid>
    ): Event("ShowcaseCreated")

    /**
     * A product shows after the showcase's other products.
     *
     * @property showcaseId the showcase
     * @property productId the product
     */
    data class ShowcaseProductAdded(
        val showcaseId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid
    ): Event("ShowcaseProductAdded")

    /**
     * A product no longer shows.
     *
     * @property showcaseId the showcase
     * @property productId the product
     */
    data class ShowcaseProductRemoved(
        val showcaseId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val productId: Uuid
    ): Event("ShowcaseProductRemoved")

    /**
     * The showcase's products were put in a new order.
     *
     * @property showcaseId the showcase
     * @property products every one of the showcase's products, in their new order
     */
    data class ShowcaseProductsReordered(
        val showcaseId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val products: List<Uuid>
    ): Event("ShowcaseProductsReordered")

    /**
     * A reservation was asked for. Each product then holds its part.
     *
     * @property reservationId the reservation
     * @property holder whatever the caller chose, such as a cart's ID
     * @property lines what to hold
     * @property expiresAt when the holds run out
     */
    data class ReservationRequested(
        val reservationId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val holder: String,
        val lines: List<ReservationLine>,
        val expiresAt: Instant
    ): Event("ReservationRequested")

    /**
     * Every product holds its part, so the reservation is complete.
     *
     * @property reservationId the reservation
     */
    data class ReservationHeld(
        val reservationId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("ReservationHeld")

    /**
     * The reservation stops expiring, because its holder is buying it.
     *
     * @property reservationId the reservation
     */
    data class ReservationPinned(
        val reservationId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("ReservationPinned")

    /**
     * The reservation can expire again, such as after a payment that didn't go through.
     *
     * @property reservationId the reservation
     */
    data class ReservationUnpinned(
        val reservationId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("ReservationUnpinned")

    /**
     * The reservation's stock was sold.
     *
     * @property reservationId the reservation
     */
    data class ReservationCommitted(
        val reservationId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant
    ): Event("ReservationCommitted")

    /**
     * The reservation's stock was given back.
     *
     * @property reservationId the reservation
     * @property reason REQUESTED or EXPIRED
     */
    data class ReservationReleased(
        val reservationId: Uuid,
        override val sequenceNumber: Int,
        override val createdAt: Instant,
        val reason: String
    ): Event("ReservationReleased")
}

// Each family is mapped on its own, which keeps every mapping exhaustive, because only each
// family is sealed

/**
 * Maps a cart's event for clients.
 *
 * @return its [Event]
 */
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
        is CartOwnerChanged ->
            Event.CartOwnerChanged(
                cartId = id.value,
                sequenceNumber,
                createdAt
            )
        is CartItemsMerged ->
            Event.CartItemsMerged(
                cartId = id.value,
                sequenceNumber,
                createdAt,
                fromCartId = from.value,
                items = items.map { Event.MergedItem(it.productId.value, it.quantity) }
            )
        is CartMerged ->
            Event.CartMerged(
                cartId = id.value,
                sequenceNumber,
                createdAt,
                intoCartId = into.value
            )
    }

/**
 * Maps a product's stock event for clients.
 *
 * @return its [Event]
 */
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

/**
 * Maps a checkout's event for clients.
 *
 * @return its [Event]
 */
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

/**
 * Maps a product's event for clients.
 *
 * @return its [Event]
 */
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

/**
 * Maps an order's event for clients.
 *
 * @return its [Event]
 */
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

/**
 * Maps the payment processor's webhook for clients.
 *
 * @return its [Event]
 */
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

/** The stable code for the error */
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

/**
 * Maps an attribute's event for clients.
 *
 * @return its [Event]
 */
fun AttributeEvent.toApi(): Event =
    when (this) {
        is AttributeCreated ->
            Event.AttributeCreated(attributeId = attributeId.value, sequenceNumber, createdAt, name = names.defaultName())
        is AttributeRenamed ->
            Event.AttributeRenamed(attributeId = attributeId.value, sequenceNumber, createdAt, name = names.defaultName())
    }

/**
 * Maps a family's event for clients.
 *
 * @return its [Event]
 */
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

/**
 * Maps a product's values in its family for clients.
 *
 * @return each value, by its attribute's ID
 */
internal fun VariantValues.toApi(): Map<Uuid, String> =
    byAttribute.entries.associate { (attributeId, value) -> attributeId.value to value.value }

/**
 * Maps a showcase's event for clients.
 *
 * @return its [Event]
 */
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

/**
 * Maps a reservation's event for clients.
 *
 * @return its [Event]
 */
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

/**
 * Maps an event from an entity's log for clients.
 *
 * @return its [Event]
 */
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
