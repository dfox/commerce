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
 * Every topic on the broker. Each context's integration events are a contract with the others,
 * each family of domain events is the record of what its aggregates did, dead letters are what
 * the subscriptions gave up on and what people did about them, and operations holds what services
 * did and the errors they returned, for the people running the application.
 * [ownership] says which of their streams this node may write, with the epoch it claimed each with,
 * [nodes] are the other nodes, which a change to an entity this node doesn't own is sent to, and
 * [sweeper] says whether this node sweeps and seeds.
 */
class Topics(
    val sales: EventLog<SalesIntegrationEvent>,
    val inventory: EventLog<InventoryIntegrationEvent>,
    val payments: EventLog<PaymentsIntegrationEvent>,
    val carts: EventLog<CartEvent>,
    val checkouts: EventLog<CheckoutEvent>,
    val orders: EventLog<OrderEvent>,
    val products: EventLog<ProductEvent>,
    val attributes: EventLog<AttributeEvent>,
    val stock: EventLog<InventoryEvent>,
    val reservations: EventLog<ReservationEvent>,
    val paymentWebhooks: EventLog<PaymentEvent>,
    val deadLetters: EventLog<DeadLetterEvent>,
    val operations: EventLog<OperationRecord>,
    val ownership: Ownership = SoleOwner,
    val nodes: Nodes? = null,
    val sweeper: Sweeper = SoleSweeper
) {
    val all: List<EventLog<*>> =
        listOf(
            sales,
            inventory,
            payments,
            carts,
            checkouts,
            orders,
            products,
            attributes,
            stock,
            reservations,
            paymentWebhooks,
            deadLetters,
            operations
        )

    /** How long each step of saving takes on this node, for every repository */
    val timings = SaveTimings()

    /** Where an aggregate saved in [log] records its changes, as this node */
    fun <E : Any> aggregateLogOf(log: EventLog<E>): AggregateLog<E> = AggregateLog(log, ownership, nodes, timings)
}
