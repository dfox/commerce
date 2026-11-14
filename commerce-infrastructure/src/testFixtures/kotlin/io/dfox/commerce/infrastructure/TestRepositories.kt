package io.dfox.commerce.infrastructure

import io.dfox.commerce.infrastructure.catalog.attribute.EventSourcedAttributeRepository
import io.dfox.commerce.infrastructure.catalog.product.EventSourcedProductRepository
import io.dfox.commerce.infrastructure.inventory.EventSourcedInventoryRepository
import io.dfox.commerce.infrastructure.inventory.EventSourcedReservationRepository
import io.dfox.commerce.infrastructure.inventory.EventSourcedRestockRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.operations.deadletter.EventSourcedDeadLetterRepository
import io.dfox.commerce.infrastructure.payments.EventSourcedRefundRepository
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.infrastructure.sales.cart.EventSourcedCartRepository
import io.dfox.commerce.infrastructure.sales.checkout.EventSourcedCheckoutRepository
import io.dfox.commerce.infrastructure.sales.order.EventSourcedOrderRepository
import io.dfox.commerce.service.now
import kotlin.time.Instant

// Each repository on its own topic and the test's store, as the application wires it

fun TestServers.cartRepository() = EventSourcedCartRepository(aggregateLog(TopicSpecs.carts), store)

fun TestServers.checkoutRepository() = EventSourcedCheckoutRepository(aggregateLog(TopicSpecs.checkouts), store)

fun TestServers.orderRepository() = EventSourcedOrderRepository(aggregateLog(TopicSpecs.orders), store)

fun TestServers.productRepository() = EventSourcedProductRepository(aggregateLog(TopicSpecs.products), store)

fun TestServers.attributeRepository() = EventSourcedAttributeRepository(aggregateLog(TopicSpecs.attributes), store)

fun TestServers.inventoryRepository() = EventSourcedInventoryRepository(aggregateLog(TopicSpecs.stock), store)

fun TestServers.reservationRepository() = EventSourcedReservationRepository(aggregateLog(TopicSpecs.reservations), store)

fun TestServers.restockRepository() = EventSourcedRestockRepository(aggregateLog(TopicSpecs.inventory), store)

fun TestServers.refundRepository() = EventSourcedRefundRepository(aggregateLog(TopicSpecs.payments), store)

fun TestServers.deadLetterRepository() = EventSourcedDeadLetterRepository(aggregateLog(TopicSpecs.deadLetters), store)

fun TestServers.paymentProcessor(clock: () -> Instant = ::now) =
    FakePaymentProcessor(aggregateLog(TopicSpecs.paymentWebhooks), store, clock)
