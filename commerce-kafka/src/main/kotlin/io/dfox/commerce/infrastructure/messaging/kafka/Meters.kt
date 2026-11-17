package io.dfox.commerce.infrastructure.messaging.kafka

/**
 * The label that says which of a node's Kafka clients a metric is from: `aggregates` for the
 * saves' Kafka Streams, `sales-report` for the sales report's, or a consumer group's name, such as
 * a subscription's. Kafka's own labels name the client by an ID that changes with each start, so a
 * dashboard couldn't tell them apart without it. Every Kafka client has it, since Prometheus
 * refuses a metric whose labels differ from another of the same name, and Micrometer then drops
 * it without a word.
 */
internal const val CLIENT_TAG = "client"
