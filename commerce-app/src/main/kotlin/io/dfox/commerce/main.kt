package io.dfox.commerce

import io.dfox.commerce.http.configureRouting
import io.dfox.commerce.http.configureSerialization
import io.dfox.commerce.infrastructure.messaging.Topics
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaConfig
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaTopics
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.autohead.*

fun main(args: Array<String>) {
    val kafka = kafkaConfig()?.let { config ->
        // The topics are the store, so they're kept unless a fresh start is asked for
        KafkaTopics.open(config, reset = System.getenv("COMMERCE_KAFKA_RESET") == "true")
    }

    embeddedServer(Netty, port = 8080) {
        configureSerialization()
        install(AutoHeadResponse)

        val dependencies = Dependencies(topics = kafka?.let(::topicsOn) ?: Topics())
        val _ = dependencies.eventLogger.launchIn(this)
        val _ = dependencies.cartSnapshotUpdates.launchIn(this)
        val _ = dependencies.reservationExpiry.launchIn(this)
        val _ = dependencies.completionRecovery.launchIn(this)
        val _ = dependencies.messaging.launchIn(this)
        monitor.subscribe(ApplicationStopped) { kafka?.close() }

        configureRouting(
            cartService = dependencies.cartService,
            checkoutService = dependencies.checkoutService,
            adminService = dependencies.adminService,
            returnService = dependencies.returnService,
            eventFeed = dependencies.eventFeed
        )

    }.start(wait = true)
}

/** Kafka's config if KAFKA_BOOTSTRAP_SERVERS is set, or null to keep the topics in memory */
private fun kafkaConfig(): KafkaConfig? =
    System.getenv("KAFKA_BOOTSTRAP_SERVERS")?.let { servers -> KafkaConfig(bootstrapServers = servers) }

private fun topicsOn(kafka: KafkaTopics): Topics =
    Topics(
        sales = kafka.sales,
        inventory = kafka.inventory,
        payments = kafka.payments,
        carts = kafka.carts,
        checkouts = kafka.checkouts,
        orders = kafka.orders,
        products = kafka.products,
        stock = kafka.stock,
        reservations = kafka.reservations,
        paymentWebhooks = kafka.paymentWebhooks,
        operations = kafka.operations,
        transactions = kafka.transactions
    )
