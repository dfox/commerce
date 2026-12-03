package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.inventory.ReservationEvent
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.operations.deadletter.DeadLetterEvent
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.CaptureNotFound
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentRefunded
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.PaymentVoided
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.domain.sales.shopper.ShopperEvent

/**
 * Every topic, and what each is kept in order by: an integration event by its own key, a domain
 * event by its aggregate, and an operation by the service that reported it
 */
object TopicSpecs {
    /** The sales context's integration events, each kept in order by its own key */
    val sales = TopicSpec<SalesIntegrationEvent>("sales") { it.key }

    /** The inventory context's integration events, each kept in order by its own key */
    val inventory = TopicSpec<InventoryIntegrationEvent>("inventory") { it.key }

    /** The payments context's integration events, each kept in order by its own key */
    val payments = TopicSpec<PaymentsIntegrationEvent>("payments") { it.key }

    /** The carts' events, kept in order by cart */
    val carts = TopicSpec<CartEvent>("carts") { it.id.toString() }

    /** The shoppers' events, kept in order by shopper */
    val shoppers = TopicSpec<ShopperEvent>("shoppers") { it.id.toString() }

    /** The checkouts' events, kept in order by checkout */
    val checkouts = TopicSpec<CheckoutEvent>("checkouts") { it.checkoutId.toString() }

    /** The orders' events, kept in order by order */
    val orders = TopicSpec<OrderEvent>("orders") { it.orderId.toString() }

    /** The products' events, kept in order by product */
    val products = TopicSpec<ProductEvent>("products") { it.productId.toString() }

    /** The attributes' events, kept in order by attribute */
    val attributes = TopicSpec<AttributeEvent>("attributes") { it.attributeId.toString() }

    /** The product families' events, kept in order by family */
    val productFamilies = TopicSpec<ProductFamilyEvent>("product-families") { it.familyId.toString() }

    /** The showcases' events, kept in order by showcase */
    val showcases = TopicSpec<ShowcaseEvent>("showcases") { it.showcaseId.toString() }

    /** Each product's stock events, kept in order by product */
    val stock = TopicSpec<InventoryEvent>("stock") { it.productId.toString() }

    /** The reservations' events, kept in order by reservation */
    val reservations = TopicSpec<ReservationEvent>("reservations") { it.reservationId.toString() }

    /**
     * A webhook is kept in order by what its call was about, which is also what the processor's
     * call took turns on: an authorization by the payment's reference, a capture or void by the
     * authorization, and a refund by the capture. The processor makes each ID in the same partition
     * as what it came from, so a payment's webhooks are kept in order together.
     */
    val paymentWebhooks = TopicSpec<PaymentEvent>("payment-webhooks", ::paymentKeyOf)

    /** The dead letters' events, kept in order by dead letter */
    val deadLetters = TopicSpec<DeadLetterEvent>("dead-letters") { it.deadLetterId.toString() }

    /** What services did and the errors they returned, kept in order by the service that reported them */
    val operations = TopicSpec<OperationRecord>("operations") { it.source }

    private fun paymentKeyOf(event: PaymentEvent): String =
        when (event) {
            is PaymentAuthorized -> event.reference
            is PaymentCaptured -> event.authorizationId
            is PaymentVoided -> event.authorizationId
            is PaymentRefunded -> event.captureId
            is PaymentFailed -> failedKeyOf(event)
        }

    /** A refused call's key, which its error names, except for an authorization, which names none */
    private fun failedKeyOf(event: PaymentFailed): String =
        when (val error = event.error) {
            is AuthorizationNotFound -> error.authorizationId
            is AuthorizationClosed -> error.authorizationId
            is CaptureNotFound -> error.captureId
            is RefundExceedsCapture -> error.captureId
            is RefundRefused -> error.captureId
            is PaymentDeclined, is InvalidPaymentMethod, PaymentUnavailable ->
                event.reference ?: throw IllegalStateException("${event.idempotencyKey} failed to authorize without a reference")
        }
}
