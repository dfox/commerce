package io.dfox.commerce.infrastructure.messaging.kafka

/**
 * Where the broker is. Every topic and consumer group is named with [prefix], such as
 * "commerce.sales", so that resetting only touches this application's own. Every topic has
 * [partitions] partitions, which is also how many nodes can share the work, and can't change once
 * the topics are made, since keys would move between partitions.
 */
data class KafkaConfig(
    val bootstrapServers: String,
    val prefix: String = "commerce.",
    val partitions: Int = 12,
    val replicationFactor: Short = 1
)
