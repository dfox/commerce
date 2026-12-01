package io.dfox.commerce.infrastructure.messaging.kafka

/**
 * Where the broker is, and how this application's topics are made on it.
 *
 * @property bootstrapServers the brokers to connect to first, such as "localhost:9092"
 * @property prefix what every topic and consumer group is named with, such as "commerce.sales", so
 * that resetting only touches this application's own
 * @property partitions how many partitions every topic has, which is also how many nodes can share
 * the work, and can't change once the topics are made, since keys would move between partitions
 * @property replicationFactor how many brokers keep a copy of each partition
 */
data class KafkaConfig(
    val bootstrapServers: String,
    val prefix: String = "commerce.",
    val partitions: Int = 12,
    val replicationFactor: Short = 1
)
