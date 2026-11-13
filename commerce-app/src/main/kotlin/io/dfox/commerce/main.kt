package io.dfox.commerce

import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchIndex
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchConfig
import io.dfox.commerce.infrastructure.search.InMemorySearchIndex
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.http.configureRouting
import io.dfox.commerce.http.configureSerialization
import io.dfox.commerce.infrastructure.PeriodicJob
import io.dfox.commerce.infrastructure.cluster.ClusterNodes
import io.dfox.commerce.infrastructure.cluster.HttpNodeTransport
import io.dfox.commerce.infrastructure.cluster.StreamOwners
import io.dfox.commerce.infrastructure.cluster.nodeRoutes
import io.dfox.commerce.infrastructure.messaging.Nodes
import io.dfox.commerce.infrastructure.messaging.Topics
import io.dfox.commerce.infrastructure.messaging.TopicServiceLog
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.redis.RedisConfig
import io.dfox.commerce.infrastructure.store.redis.RedisStore
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaConfig
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaTopics
import io.dfox.commerce.infrastructure.messaging.StoreClaims
import io.dfox.commerce.infrastructure.StoreCodecs
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.autohead.*
import io.ktor.server.routing.*
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration.Companion.seconds

fun main(args: Array<String>) {
    // First, so that it sees every coroutine
    if (System.getenv("COMMERCE_DEBUG_PROBES") != null) {
        CoroutineDump.install()
    }
    val kafkaConfig = kafkaConfig()
    val redisConfig = redisConfig()
    val openSearchConfig = openSearchConfig()
    // Redis holds a copy of the topics, which in memory start empty every time, and the claims
    // that fence a node off from the partitions it lost, which in memory would start again at
    // every restart, below the claims already in the topics. OpenSearch holds the product
    // search, which nodes share, where in memory each would find only the products it had
    // indexed itself.
    if (listOf(kafkaConfig, redisConfig, openSearchConfig).map { it == null }.toSet().size > 1) {
        throw IllegalStateException("KAFKA_BOOTSTRAP_SERVERS, REDIS_URL and OPENSEARCH_URL are set together or not at all")
    }
    val redis = redisConfig?.let { config -> RedisStore(config, StoreCodecs.all) }
    val openSearch = openSearchConfig?.let { config -> OpenSearchIndex(config, IndexedProductSearch.SORTS) }
    val kafka = kafkaConfig?.let { config ->
        // The topics are the store, so they're kept. Only reset.sh clears them, since a node that
        // cleared them as it started would delete them from under the others.
        KafkaTopics.open(config, reset = false, StoreClaims(checkNotNull(redis)))
    }

    val port = System.getenv("COMMERCE_PORT")?.toInt() ?: DEFAULT_PORT
    // Where other nodes reach this one, which they find in the store
    val address = System.getenv("COMMERCE_ADDRESS") ?: "http://localhost:$port"
    val node = commerceNode(kafka, redis, openSearch, port, address, seed = Fixtures.seed + Catalog.load())
    runBlocking {
        node.start()
        // Until the server stops, as it does when the process is told to
        node.server.application.coroutineContext.job.join()
    }
}

/** A node's HTTP server and everything it serves, wired together, which [start] starts */
class CommerceNode(val server: EmbeddedServer<*, *>, val dependencies: Dependencies) {

    /**
     * Starts the server, then seeds the shop, and once it has, starts the subscriptions, the logger
     * and the sweeps. The server comes first so that this node answers the others while they seed,
     * as they may need it to. Shoppers are served while it seeds too, so on a first start the
     * products appear as they're saved. If the seed fails, the server stops, as there's nothing
     * left to do about it but start again.
     */
    suspend fun start() {
        val _ = server.startSuspend(wait = false)
        try {
            dependencies.seedShop()
        } catch (e: Exception) {
            server.stopSuspend()
            throw e
        }
        val application = server.application
        val _ = dependencies.eventLogger.launchIn(application)
        val _ = dependencies.cartSnapshotUpdates.launchIn(application)
        val _ = dependencies.cartExpiry.launchIn(application)
        val _ = dependencies.reservationExpiry.launchIn(application)
        val _ = dependencies.completionRecovery.launchIn(application)
        val _ = dependencies.messaging.launchIn(application)
    }
}

/**
 * A node on [kafka], [redis] and [openSearch], or in memory where they're null, serving on [port],
 * where other nodes reach it at [address]. Nodes share the store and the search, so only with
 * Redis and OpenSearch can there be more than one. Stopping the server closes [kafka], [redis]
 * and [openSearch], which hands this node's partitions to the others. [seed] is what the shop
 * starts with the first time.
 */
fun commerceNode(
    kafka: KafkaTopics?,
    redis: RedisStore?,
    openSearch: OpenSearchIndex?,
    port: Int,
    address: String,
    seed: Seed = Fixtures.seed
): CommerceNode {
    val owners = if (kafka != null && redis != null) StreamOwners(kafka.ownership, redis, address) else null
    owners?.let { runBlocking { it.register() } }
    val nodes = owners?.let { ClusterNodes(it, HttpNodeTransport()) }
    val topics = kafka?.let { topicsOn(it, nodes) } ?: Topics()
    val dependencies = Dependencies(
        topics = topics,
        store = redis ?: InMemoryStore(),
        searchIndex = openSearch ?: InMemorySearchIndex(IndexedProductSearch.SORTS),
        seed = seed
    )

    val server = embeddedServer(Netty, port = port) {
        configureSerialization()
        install(AutoHeadResponse)

        owners?.let {
            val ownersLog = TopicServiceLog("cluster", topics.operations)
            val _ = PeriodicJob("stream-owners", OWNERS_INTERVAL, ownersLog) { it.register() }.launchIn(this)
        }
        routing { nodeRoutes(dependencies.nodeRequests) }
        monitor.subscribe(ApplicationStopped) {
            kafka?.close()
            redis?.close()
            openSearch?.close()
        }

        configureRouting(
            cartService = dependencies.cartService,
            checkoutService = dependencies.checkoutService,
            adminService = dependencies.adminService,
            returnService = dependencies.returnService,
            deadLetterService = dependencies.deadLetterService,
            eventFeed = dependencies.eventFeed
        )
    }
    return CommerceNode(server, dependencies)
}

/** Kafka's config if KAFKA_BOOTSTRAP_SERVERS is set, or null to keep the topics in memory */
private fun kafkaConfig(): KafkaConfig? =
    System.getenv("KAFKA_BOOTSTRAP_SERVERS")?.let { servers -> KafkaConfig(bootstrapServers = servers) }

/** Redis's config if REDIS_URL is set, such as "redis://localhost:6379", or null to keep the store in memory */
private fun redisConfig(): RedisConfig? = System.getenv("REDIS_URL")?.let { url -> RedisConfig(url) }

/** OpenSearch's config if OPENSEARCH_URL is set, such as "http://localhost:9200", or null to search in memory */
private fun openSearchConfig(): OpenSearchConfig? = System.getenv("OPENSEARCH_URL")?.let { url -> OpenSearchConfig(url) }

/** How often a node records itself as the owner of the streams it has just taken over */
private val OWNERS_INTERVAL = 1.seconds

private const val DEFAULT_PORT = 8080

private fun topicsOn(kafka: KafkaTopics, nodes: Nodes?): Topics =
    Topics(
        sales = kafka.sales,
        inventory = kafka.inventory,
        payments = kafka.payments,
        carts = kafka.carts,
        checkouts = kafka.checkouts,
        orders = kafka.orders,
        products = kafka.products,
        attributes = kafka.attributes,
        stock = kafka.stock,
        reservations = kafka.reservations,
        paymentWebhooks = kafka.paymentWebhooks,
        deadLetters = kafka.deadLetters,
        operations = kafka.operations,
        ownership = kafka.ownership,
        nodes = nodes
    )
