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
 * [ownership] says which of their streams this node may write, with the epoch it claimed each with, and
 * [nodes] are the other nodes, which a change to an entity this node doesn't own is sent to.
 */
class Topics(
    val sales: EventLog<SalesIntegrationEvent> = InMemoryEventLog(TopicSpecs.sales),
    val inventory: EventLog<InventoryIntegrationEvent> = InMemoryEventLog(TopicSpecs.inventory),
    val payments: EventLog<PaymentsIntegrationEvent> = InMemoryEventLog(TopicSpecs.payments),
    val carts: EventLog<CartEvent> = InMemoryEventLog(TopicSpecs.carts),
    val checkouts: EventLog<CheckoutEvent> = InMemoryEventLog(TopicSpecs.checkouts),
    val orders: EventLog<OrderEvent> = InMemoryEventLog(TopicSpecs.orders),
    val products: EventLog<ProductEvent> = InMemoryEventLog(TopicSpecs.products),
    val attributes: EventLog<AttributeEvent> = InMemoryEventLog(TopicSpecs.attributes),
    val stock: EventLog<InventoryEvent> = InMemoryEventLog(TopicSpecs.stock),
    val reservations: EventLog<ReservationEvent> = InMemoryEventLog(TopicSpecs.reservations),
    val paymentWebhooks: EventLog<PaymentEvent> = InMemoryEventLog(TopicSpecs.paymentWebhooks),
    val deadLetters: EventLog<DeadLetterEvent> = InMemoryEventLog(TopicSpecs.deadLetters),
    // Every refused request adds to it, so it keeps only the newest
    val operations: EventLog<OperationRecord> = InMemoryEventLog(TopicSpecs.operations, retention = OPERATIONS_RETENTION),
    val ownership: Ownership = SoleOwner,
    val nodes: Nodes? = null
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

    /** Where an aggregate saved in [log] records its changes, as this node */
    fun <E : Any> aggregateLogOf(log: EventLog<E>): AggregateLog<E> = AggregateLog(log, ownership, nodes)

    private companion object {
        const val OPERATIONS_RETENTION = 10_000
    }
}
