package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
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
import io.dfox.commerce.domain.sales.shopper.ShopperEvent

/**
 * Every topic on the broker, as the rest of the application uses them.
 *
 * Each context's integration events are a contract with the others, each family of domain events
 * is the record of what its aggregates did, dead letters are what the subscriptions gave up on and
 * what people did about them, and operations holds what services did and the errors they returned,
 * for the people running the application.
 *
 * @property sales the sales context's integration events
 * @property inventory the inventory context's integration events
 * @property payments the payments context's integration events
 * @property carts the carts' events
 * @property shoppers the shoppers' events
 * @property checkouts the checkouts' events
 * @property orders the orders' events
 * @property products the products' events
 * @property attributes the attributes' events
 * @property productFamilies the product families' events
 * @property showcases the showcases' events
 * @property stock each product's stock events
 * @property reservations the reservations' events
 * @property paymentWebhooks the payment processor's webhooks
 * @property deadLetters the dead letters' events
 * @property operations what services did and the errors they returned
 * @property sweeper whether this node sweeps and seeds
 */
class Topics(
    val sales: EventLog<SalesIntegrationEvent>,
    val inventory: EventLog<InventoryIntegrationEvent>,
    val payments: EventLog<PaymentsIntegrationEvent>,
    val carts: EventLog<CartEvent>,
    val shoppers: EventLog<ShopperEvent>,
    val checkouts: EventLog<CheckoutEvent>,
    val orders: EventLog<OrderEvent>,
    val products: EventLog<ProductEvent>,
    val attributes: EventLog<AttributeEvent>,
    val productFamilies: EventLog<ProductFamilyEvent>,
    val showcases: EventLog<ShowcaseEvent>,
    val stock: EventLog<InventoryEvent>,
    val reservations: EventLog<ReservationEvent>,
    val paymentWebhooks: EventLog<PaymentEvent>,
    val deadLetters: EventLog<DeadLetterEvent>,
    val operations: EventLog<OperationRecord>,
    val sweeper: Sweeper = SoleSweeper
) {
    /** Every topic, such as for a logger that reads them all */
    val all: List<EventLog<*>> =
        listOf(
            sales,
            inventory,
            payments,
            carts,
            shoppers,
            checkouts,
            orders,
            products,
            attributes,
            productFamilies,
            showcases,
            stock,
            reservations,
            paymentWebhooks,
            deadLetters,
            operations
        )
}
