package io.dfox.commerce.infrastructure

// Each repository saved through the test's aggregates, as the application wires them

fun TestServers.cartRepository() = aggregates.cartRepository

fun TestServers.checkoutRepository() = aggregates.checkoutRepository

fun TestServers.orderRepository() = aggregates.orderRepository

fun TestServers.productRepository() = aggregates.productRepository

fun TestServers.attributeRepository() = aggregates.attributeRepository

fun TestServers.inventoryRepository() = aggregates.inventoryRepository

fun TestServers.reservationRepository() = aggregates.reservationRepository

fun TestServers.restockRepository() = aggregates.restockRepository

fun TestServers.refundRepository() = aggregates.refundRepository

fun TestServers.deadLetterRepository() = aggregates.deadLetterRepository

fun TestServers.paymentProcessor() = aggregates.paymentProcessor
