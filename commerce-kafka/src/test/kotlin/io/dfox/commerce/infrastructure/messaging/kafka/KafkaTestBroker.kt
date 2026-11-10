package io.dfox.commerce.infrastructure.messaging.kafka

import org.testcontainers.kafka.KafkaContainer
import org.testcontainers.utility.DockerImageName
import kotlin.uuid.Uuid

/**
 * One broker, in a container, shared by every test in the run, since it takes seconds to start.
 * Testcontainers removes it when the run ends.
 */
internal object KafkaTestBroker {
    private val kafka = KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0")).apply { start() }

    /** A config with a prefix of its own, so that one test's topics and groups never meet another's */
    fun config(): KafkaConfig = KafkaConfig(bootstrapServers = kafka.bootstrapServers, prefix = "test-${Uuid.random()}.")

    /** A connection for tests that make their own topics, each with a name of its own */
    val connection: KafkaConnection by lazy { KafkaConnection(config()) }
}
