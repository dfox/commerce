package io.dfox.commerce.infrastructure.messaging.kafka

/**
 * Where the broker is. Every topic and consumer group is named with [prefix], such as
 * "commerce.sales", so that resetting only touches this application's own.
 */
data class KafkaConfig(
    val bootstrapServers: String,
    val prefix: String = "commerce.",
    val partitions: Int = 2,
    val replicationFactor: Short = 1
)
