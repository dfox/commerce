package io.dfox.commerce

import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchIndex
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchConfig
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.http.configureRouting
import io.dfox.commerce.http.configureSerialization
import io.dfox.commerce.infrastructure.PeriodicJob
import io.dfox.commerce.infrastructure.cluster.ClusterNodes
import io.dfox.commerce.infrastructure.cluster.HttpNodeTransport
import io.dfox.commerce.infrastructure.cluster.OwnerForwarding
import io.dfox.commerce.infrastructure.cluster.StreamOwners
import io.dfox.commerce.infrastructure.cluster.nodeRoutes
import io.dfox.commerce.infrastructure.messaging.Nodes
import io.dfox.commerce.infrastructure.messaging.Topics
import io.dfox.commerce.infrastructure.messaging.TopicServiceLog
import io.dfox.commerce.infrastructure.store.redis.RedisConfig
import io.dfox.commerce.infrastructure.store.redis.RedisStore
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaConfig
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaTopics
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsProductSalesReport
import io.dfox.commerce.infrastructure.messaging.StoreClaims
import io.dfox.commerce.infrastructure.StoreCodecs
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.autohead.*
import io.ktor.server.plugins.doublereceive.*
import io.ktor.server.routing.*
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import sun.misc.Signal
import kotlin.time.Duration.Companion.seconds

fun main(args: Array<String>) {
    // First, so that it sees every coroutine
    val probes = System.getenv("COMMERCE_DEBUG_PROBES") != null
    if (probes) {
        CoroutineDump.install()
    }
    val redis = RedisStore(RedisConfig(setting("REDIS_URL")), StoreCodecs.all)
    val openSearch = OpenSearchIndex(OpenSearchConfig(setting("OPENSEARCH_URL")), IndexedProductSearch.SORTS)
    // The topics are the store, so they're kept. Only reset.sh clears them, since a node that
    // cleared them as it started would delete them from under the others.
    val kafkaConfig = KafkaConfig(bootstrapServers = setting("KAFKA_BOOTSTRAP_SERVERS"))
    val kafka = KafkaTopics.open(kafkaConfig, reset = false, StoreClaims(redis))
    // Which sales report the admin reads, to compare the one on the store with the one on Kafka Streams
    val streamsSalesReport = when (val report = System.getenv("COMMERCE_SALES_REPORT") ?: "store") {
        "store" -> null
        "streams" -> StreamsProductSalesReport(kafkaConfig)
        else -> throw IllegalStateException("COMMERCE_SALES_REPORT is $report, but can only be store or streams")
    }

    val port = System.getenv("COMMERCE_PORT")?.toInt() ?: DEFAULT_PORT
    // Where other nodes reach this one, which they find in the store
    val address = System.getenv("COMMERCE_ADDRESS") ?: "http://localhost:$port"
    val node = commerceNode(
        kafka,
        redis,
        openSearch,
        port,
        address,
        aggregates = StreamsAggregates(kafkaConfig),
        seed = Fixtures.seed + Catalog.load(),
        streamsSalesReport = streamsSalesReport
    )
    // What a load test needs to see where requests wait, written on each `kill -5`
    val _ = Signal.handle(Signal("TRAP")) {
        print(node.dependencies.topics.timings.take())
        if (probes) {
            print(CoroutineDump.summary())
        }
        System.out.flush()
    }
    runBlocking {
        node.start()
        // Until the server stops, as it does when the process is told to
        node.server.application.coroutineContext.job.join()
    }
}

/**
 * A node's HTTP server and everything it serves, wired together, which [start] starts, with
 * [owners], where it finds which node owns each stream
 */
class CommerceNode(
    val server: EmbeddedServer<*, *>,
    val dependencies: Dependencies,
    val owners: StreamOwners,
    private val aggregates: StreamsAggregates,
    private val streamsSalesReport: StreamsProductSalesReport? = null
) {

    /**
     * Starts the server, then seeds the shop, and once it has, starts the subscriptions, the logger
     * and the sweeps. The server comes first so that this node answers the others while they seed,
     * as they may need it to. Shoppers are served while it seeds too, so on a first start the
     * products appear as they're saved. If the seed fails, the server stops, as there's nothing
     * left to do about it but start again.
     */
    suspend fun start() {
        val _ = server.startSuspend(wait = false)
        // Before anything reads the sales, which it can't until its first generation runs
        // Saves of what's moved to Streams wait on it, and seeding saves attributes
        aggregates.start(server.application)
        streamsSalesReport?.let { report -> val _ = report.start(server.application) }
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
 * A node on [kafka], [redis] and [openSearch], serving on [port], where other nodes reach it at
 * [address]. Nodes share the topics, the store and the search. Stopping the server closes [kafka],
 * [redis] and [openSearch], which hands this node's partitions to the others. [seed] is what the
 * shop starts with the first time. [aggregates] are those saved through Kafka Streams, and
 * [streamsSalesReport], if there is one, is read in place of the report on the store. The node
 * starts and closes both with its server.
 */
fun commerceNode(
    kafka: KafkaTopics,
    redis: RedisStore,
    openSearch: OpenSearchIndex,
    port: Int,
    address: String,
    aggregates: StreamsAggregates,
    seed: Seed = Fixtures.seed,
    streamsSalesReport: StreamsProductSalesReport? = null
): CommerceNode {
    val owners = StreamOwners(kafka.ownership, redis, address)
    runBlocking { owners.register() }
    val nodes = ClusterNodes(owners, HttpNodeTransport())
    val topics = topicsOn(kafka, nodes)
    val dependencies = Dependencies(
        topics,
        redis,
        openSearch,
        cartRepository = aggregates.cartRepository,
        checkoutRepository = aggregates.checkoutRepository,
        orderRepository = aggregates.orderRepository,
        productRepository = aggregates.productRepository,
        attributeRepository = aggregates.attributeRepository,
        inventoryRepository = aggregates.inventoryRepository,
        reservationRepository = aggregates.reservationRepository,
        restockRepository = aggregates.restockRepository,
        refundRepository = aggregates.refundRepository,
        deadLetterRepository = aggregates.deadLetterRepository,
        paymentProcessor = aggregates.paymentProcessor,
        seed = seed,
        otherSalesReport = streamsSalesReport,
        translatesSales = false
    )

    val server = embeddedServer(Netty, port = port) {
        configureSerialization()
        install(AutoHeadResponse)
        // Before routing, so a write about a key another node owns is handled there instead
        install(DoubleReceive)
        install(OwnerForwarding) {
            routes = KeyedRoutes.all
            streamOfKey = topics.carts::streamOfKey
            ownership = topics.ownership
            this.owners = owners
        }

        val ownersLog = TopicServiceLog("cluster", topics.operations)
        val _ = PeriodicJob("stream-owners", OWNERS_INTERVAL, ownersLog) { owners.register() }.launchIn(this)
        routing { nodeRoutes(dependencies.nodeRequests) }
        monitor.subscribe(ApplicationStopped) {
            streamsSalesReport?.close()
            aggregates.close()
            kafka.close()
            redis.close()
            openSearch.close()
        }

        configureRouting(
            cartService = dependencies.cartService,
            checkoutService = dependencies.checkoutService,
            adminService = dependencies.adminService,
            returnService = dependencies.returnService,
            deadLetterService = dependencies.deadLetterService,
            entityHistoryService = dependencies.entityHistoryService,
            eventFeed = dependencies.eventFeed
        )
    }
    return CommerceNode(server, dependencies, owners, aggregates, streamsSalesReport)
}

/**
 * The environment variable [name], such as REDIS_URL, which says where one of the servers the
 * application runs on is
 *
 * @throws IllegalStateException if it isn't set, since the application can't run without them
 */
private fun setting(name: String): String =
    System.getenv(name) ?: throw IllegalStateException("$name isn't set. ./start.sh starts Kafka, Redis and OpenSearch and sets it.")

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
