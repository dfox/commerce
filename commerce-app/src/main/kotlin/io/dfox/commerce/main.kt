package io.dfox.commerce

import io.dfox.commerce.http.configureRouting
import io.dfox.commerce.http.configureSerialization
import io.dfox.commerce.infrastructure.StoreCodecs
import io.dfox.commerce.infrastructure.messaging.Topics
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.redis.RedisConfig
import io.dfox.commerce.infrastructure.store.redis.RedisStore
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaConfig
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaTopics
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.autohead.*
import kotlinx.coroutines.runBlocking

fun main(args: Array<String>) {
    val reset = System.getenv("COMMERCE_KAFKA_RESET") == "true"
    val kafka = kafkaConfig()?.let { config ->
        // The topics are the store, so they're kept unless a fresh start is asked for
        KafkaTopics.open(config, reset)
    }
    val redis = redisConfig()?.let { config ->
        // Redis holds a copy of the topics, which in memory start empty every time
        if (kafka == null) {
            throw IllegalStateException("REDIS_URL needs KAFKA_BOOTSTRAP_SERVERS, since Redis keeps a copy of the topics")
        }
        RedisStore(config, StoreCodecs.all).also { store ->
            // A copy of topics that have been deleted would be wrong, so it goes with them
            if (reset) {
                runBlocking { store.clear() }
            }
        }
    }

    embeddedServer(Netty, port = 8080) {
        configureSerialization()
        install(AutoHeadResponse)

        val dependencies = Dependencies(topics = kafka?.let(::topicsOn) ?: Topics(), store = redis ?: InMemoryStore())
        val _ = dependencies.eventLogger.launchIn(this)
        val _ = dependencies.cartSnapshotUpdates.launchIn(this)
        val _ = dependencies.reservationExpiry.launchIn(this)
        val _ = dependencies.completionRecovery.launchIn(this)
        val _ = dependencies.messaging.launchIn(this)
        monitor.subscribe(ApplicationStopped) {
            kafka?.close()
            redis?.close()
        }

        configureRouting(
            cartService = dependencies.cartService,
            checkoutService = dependencies.checkoutService,
            adminService = dependencies.adminService,
            returnService = dependencies.returnService,
            deadLetterService = dependencies.deadLetterService,
            eventFeed = dependencies.eventFeed
        )

    }.start(wait = true)
}

/** Kafka's config if KAFKA_BOOTSTRAP_SERVERS is set, or null to keep the topics in memory */
private fun kafkaConfig(): KafkaConfig? =
    System.getenv("KAFKA_BOOTSTRAP_SERVERS")?.let { servers -> KafkaConfig(bootstrapServers = servers) }

/** Redis's config if REDIS_URL is set, such as "redis://localhost:6379", or null to keep the store in memory */
private fun redisConfig(): RedisConfig? = System.getenv("REDIS_URL")?.let { url -> RedisConfig(url) }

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
        deadLetters = kafka.deadLetters,
        operations = kafka.operations,
        transactions = kafka.transactions
    )
