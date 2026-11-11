package io.dfox.commerce.infrastructure.messaging.kafka

import org.testcontainers.kafka.KafkaContainer
import org.testcontainers.utility.DockerImageName
import kotlin.uuid.Uuid

/**
 * One broker, in a container, shared by every test in the run, since it takes seconds to start.
 * Testcontainers removes it when the run ends.
 */
object KafkaTestServer {
    // A group's first rebalance waits for more members to join, which would slow every node opened here
    private val kafka = KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0"))
        .withEnv("KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS", "0")
        .apply { start() }

    /** A config with a prefix of its own, so that one test's topics and groups never meet another's */
    fun config(): KafkaConfig = KafkaConfig(bootstrapServers = kafka.bootstrapServers, prefix = "test-${Uuid.random()}.")
}
