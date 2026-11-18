package io.dfox.commerce.infrastructure

import io.dfox.commerce.infrastructure.messaging.kafka.catalog.attribute.StreamsAttributeRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.cart.StreamsCartRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.checkout.StreamsCheckoutRepository
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsDeadLetterRepository
import io.dfox.commerce.infrastructure.messaging.kafka.Inventory.StreamsInventoryRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.order.StreamsOrderRepository
import io.dfox.commerce.infrastructure.messaging.kafka.payments.StreamsPaymentProcessor
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.product.StreamsProductRepository
import io.dfox.commerce.infrastructure.messaging.kafka.payments.StreamsRefundRepository
import io.dfox.commerce.infrastructure.messaging.kafka.Inventory.StreamsReservationRepository
import io.dfox.commerce.infrastructure.messaging.kafka.Inventory.StreamsRestockRepository

// Each repository saved through the test's aggregates, as the application wires them

fun TestServers.cartRepository() = StreamsCartRepository(aggregates)

fun TestServers.checkoutRepository() = StreamsCheckoutRepository(aggregates)

fun TestServers.orderRepository() = StreamsOrderRepository(aggregates)

fun TestServers.productRepository() = StreamsProductRepository(aggregates)

fun TestServers.attributeRepository() = StreamsAttributeRepository(aggregates)

fun TestServers.inventoryRepository() = StreamsInventoryRepository(aggregates)

fun TestServers.reservationRepository() = StreamsReservationRepository(aggregates)

fun TestServers.restockRepository() = StreamsRestockRepository(aggregates)

fun TestServers.refundRepository() = StreamsRefundRepository(aggregates)

fun TestServers.deadLetterRepository() = StreamsDeadLetterRepository(aggregates)

fun TestServers.paymentProcessor() = StreamsPaymentProcessor(aggregates)
