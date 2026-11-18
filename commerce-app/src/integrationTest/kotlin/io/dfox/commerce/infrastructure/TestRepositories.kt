package io.dfox.commerce.infrastructure

import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAttributeRepository
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsCartRepository
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsCheckoutRepository
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsDeadLetterRepository
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsInventoryRepository
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsOrderRepository
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsPaymentProcessor
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsProductRepository
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsRefundRepository
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsReservationRepository
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsRestockRepository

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
