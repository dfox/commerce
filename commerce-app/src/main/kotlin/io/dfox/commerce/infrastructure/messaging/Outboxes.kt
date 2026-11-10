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
 * Where events wait to be sent, one outbox for each topic that something in the application
 * writes to. The services' operations go straight to their topic, since there's no change for
 * them to be written with.
 */
class Outboxes {
    val sales = InMemoryOutbox<SalesIntegrationEvent>("sales")
    val inventory = InMemoryOutbox<InventoryIntegrationEvent>("inventory")
    val payments = InMemoryOutbox<PaymentsIntegrationEvent>("payments")
    val carts = InMemoryOutbox<CartEvent>("carts")
    val checkouts = InMemoryOutbox<CheckoutEvent>("checkouts")
    val orders = InMemoryOutbox<OrderEvent>("orders")
    val products = InMemoryOutbox<ProductEvent>("products")
    val stock = InMemoryOutbox<InventoryEvent>("stock")
    val paymentWebhooks = InMemoryOutbox<PaymentEvent>("payment-webhooks")

    /** A relay from each outbox to its topic */
    fun relaysTo(topics: Topics): List<OutboxRelay<*>> =
        listOf(
            OutboxRelay(sales, topics.sales),
            OutboxRelay(inventory, topics.inventory),
            OutboxRelay(payments, topics.payments),
            OutboxRelay(carts, topics.carts),
            OutboxRelay(checkouts, topics.checkouts),
            OutboxRelay(orders, topics.orders),
            OutboxRelay(products, topics.products),
            OutboxRelay(stock, topics.stock),
            OutboxRelay(paymentWebhooks, topics.paymentWebhooks)
        )
}
