package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.inventory.ReservationEvent
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.operations.deadletter.DeadLetterEvent
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent

/**
 * Every topic, and what each is kept in order by: an integration event by its own key, a domain
 * event by its aggregate, and an operation by the service that reported it
 */
object TopicSpecs {
    val sales = TopicSpec<SalesIntegrationEvent>("sales") { it.key }

    val inventory = TopicSpec<InventoryIntegrationEvent>("inventory") { it.key }

    val payments = TopicSpec<PaymentsIntegrationEvent>("payments") { it.key }

    val carts = TopicSpec<CartEvent>("carts") { it.id.toString() }

    val checkouts = TopicSpec<CheckoutEvent>("checkouts") { it.checkoutId.toString() }

    val orders = TopicSpec<OrderEvent>("orders") { it.orderId.toString() }

    val products = TopicSpec<ProductEvent>("products") { it.productId.toString() }

    val attributes = TopicSpec<AttributeEvent>("attributes") { it.attributeId.toString() }

    val stock = TopicSpec<InventoryEvent>("stock") { it.productId.toString() }

    val reservations = TopicSpec<ReservationEvent>("reservations") { it.reservationId.toString() }

    /**
     * Every webhook is the one payment account's, so they're kept in order together, in one
     * partition, and the account is one entity, saved by the node that owns that partition
     */
    val paymentWebhooks = TopicSpec<PaymentEvent>("payment-webhooks") { PAYMENT_ACCOUNT }

    val deadLetters = TopicSpec<DeadLetterEvent>("dead-letters") { it.deadLetterId.toString() }

    val operations = TopicSpec<OperationRecord>("operations") { it.source }

    /** The key of the payment processor's one account */
    const val PAYMENT_ACCOUNT = "account"
}
