package io.dfox.commerce.infrastructure.messaging.kafka

/** The shared broker, as this module's own tests reach it */
internal object KafkaTestBroker {
    /** A config with a prefix of its own, so that one test's topics and groups never meet another's */
    fun config(): KafkaConfig = KafkaTestServer.config()

    /** A connection for tests that make their own topics, each with a name of its own */
    val connection: KafkaConnection by lazy { KafkaConnection(config()) }
}
