package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent

/**
 * The family of events on each topic, and what each is kept in order by: an integration event by
 * its own key, and a domain event by its aggregate
 */
object EventCodecs {
    val sales = EventCodec(SalesIntegrationEvent::class) { it.key }

    val inventory = EventCodec(InventoryIntegrationEvent::class) { it.key }

    val payments = EventCodec(PaymentsIntegrationEvent::class) { it.key }

    val carts = EventCodec(CartEvent::class) { it.id.toString() }

    val checkouts = EventCodec(CheckoutEvent::class) { it.checkoutId.toString() }

    val orders = EventCodec(OrderEvent::class) { it.orderId.toString() }

    val products = EventCodec(ProductEvent::class) { it.productId.toString() }

    val stock = EventCodec(InventoryEvent::class) { it.productId.toString() }

    /** A payment's webhooks are kept in order by its reference, and the few without one together */
    val paymentWebhooks = EventCodec(PaymentEvent::class) { it.reference ?: UNREFERENCED }

    private const val UNREFERENCED = "unreferenced"
}
