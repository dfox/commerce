package io.dfox.commerce

import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchIndex
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchConfig
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchRecordIndex
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.catalog.photo.s3.S3Config
import io.dfox.commerce.infrastructure.catalog.photo.s3.S3PhotoStore
import io.dfox.commerce.http.Keycloak
import io.dfox.commerce.http.SessionKey
import io.dfox.commerce.http.configureRouting
import io.dfox.commerce.http.configureSerialization
import io.dfox.commerce.infrastructure.PeriodicJob
import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.dfox.commerce.infrastructure.messaging.Topics
import io.dfox.commerce.infrastructure.messaging.TopicServiceLog
import io.dfox.commerce.infrastructure.messaging.Via
import io.dfox.commerce.service.Actor
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaConfig
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaTopics
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsProductSalesReport
import io.dfox.commerce.seed.Catalog
import io.dfox.commerce.seed.Fixtures
import io.dfox.commerce.seed.GeneratedImages
import io.dfox.commerce.seed.Seed
import io.dfox.commerce.seed.Seeder
import io.ktor.server.application.*
import io.ktor.server.metrics.micrometer.*
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.autohead.*
import io.ktor.server.routing.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import sun.misc.Signal
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.seconds

/**
 * Runs a node on the servers the environment names, with its metrics on a port of their own, until
 * the process is told to stop.
 *
 * @param args ignored, since the environment configures the node
 */
fun main(args: Array<String>) {
    // First, so that it sees every coroutine
    val probes = System.getenv("COMMERCE_DEBUG_PROBES") != null
    if (probes) {
        CoroutineDump.install()
    }
    // Every node's metrics are kept here, and served on a port of their own
    val meters = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
    val openSearchConfig = OpenSearchConfig(setting("OPENSEARCH_URL"))
    val openSearch = OpenSearchIndex(openSearchConfig, IndexedProductSearch.SORTS)
    val recordIndex = OpenSearchRecordIndex(openSearchConfig)
    val photos = S3PhotoStore(S3Config(setting("S3_URL"), setting("S3_ACCESS_KEY"), setting("S3_SECRET_KEY")))
    // The topics are the store, so they're kept. Only reset.sh clears them, since a node that
    // cleared them as it started would delete them from under the others.
    val kafkaConfig = KafkaConfig(bootstrapServers = setting("KAFKA_BOOTSTRAP_SERVERS"))
    val kafka = KafkaTopics.open(kafkaConfig, reset = false, meters)

    val port = System.getenv("COMMERCE_PORT")?.toInt() ?: DEFAULT_PORT
    // No key in the repository to fall back to, since anyone who read it could make sessions
    val sessionKey = SessionKey.parse(setting("COMMERCE_SESSION_KEY"))
        ?: throw IllegalStateException("COMMERCE_SESSION_KEY must be at least ${SessionKey.MIN_BYTES} bytes, in base64.")
    val keycloak = Keycloak(setting("KEYCLOAK_URL"), KEYCLOAK_CLIENT_ID, setting("KEYCLOAK_CLIENT_SECRET"))
    val node = commerceNode(
        kafka,
        openSearch,
        recordIndex,
        photos,
        port,
        sessionKey,
        keycloak,
        // Where browsers reach the shop, which in a cluster is the balancer rather than this node
        shopUrl = setting("COMMERCE_URL"),
        aggregates = StreamsAggregates(kafkaConfig, meters = meters),
        salesReport = StreamsProductSalesReport(kafkaConfig, meters = meters),
        seed = Fixtures.seed + Catalog.load(),
        // Only a server started from the project has them, which ./start.sh says
        generatedImages = System.getenv("COMMERCE_GENERATED_IMAGES")?.let { directory -> GeneratedImages(Path(directory)) },
        meters = meters
    )
    // Beside the shop's port, so each node in a cluster has its own without being told
    val metricsPort = System.getenv("COMMERCE_METRICS_PORT")?.toInt() ?: (port + METRICS_PORT_OFFSET)
    // Before the node, so that what it does while it starts can be watched
    val metrics = metricsServer(meters, metricsPort).start(wait = false)
    // What a load test needs to see where requests wait, written on each `kill -5`. It's always
    // handled, since a signal nothing handles would stop the server.
    val _ = Signal.handle(Signal("TRAP")) {
        if (probes) {
            print(CoroutineDump.summary())
            System.out.flush()
        }
    }
    runBlocking {
        node.start()
        // Until the server stops, as it does when the process is told to
        node.server.application.coroutineContext.job.join()
    }
    metrics.stop()
}

/**
 * A node's HTTP server and everything it serves, wired together, which [start] starts.
 *
 * @property server the HTTP server
 * @property dependencies every component, wired by hand
 * @param seeder seeds the shop
 * @param seeding seeds on a node that has taken over the sweeping since it started, as
 * [Seeder.seedShop] says
 * @param aggregates what saves every aggregate, which starts with the server
 * @param salesReport what counts the sales, which starts with the server
 * @param started what the server reads to know whether it may answer requests yet
 */
class CommerceNode(
    val server: EmbeddedServer<*, *>,
    val dependencies: Dependencies,
    private val seeder: Seeder,
    private val seeding: PeriodicJob,
    private val aggregates: StreamsAggregates,
    private val salesReport: StreamsProductSalesReport,
    private val started: AtomicBoolean
) {

    /**
     * Starts the server, which answers 503 until the aggregates and the sales report run, then
     * seeds the shop, and once it has, starts the subscriptions, the logger, the index of records
     * and the sweeps.
     * Shoppers are served while it seeds, so on a first start the products appear as they're
     * saved. If the seed fails, the server stops, as there's nothing left to do about it but start
     * again.
     */
    suspend fun start() {
        val _ = server.startSuspend(wait = false)
        // Every save waits on the aggregates, and every read of the sales on the report's first generation
        aggregates.start(server.application)
        val _ = salesReport.start(server.application)
        started.set(true)
        try {
            // No request starts it, so it names itself, as the seeding job's runs do
            withContext(CorrelationId.random() + Actor.Process(SEEDING) + Via(SEEDING)) { seeder.seedShop() }
        } catch (e: Exception) {
            server.stopSuspend()
            throw e
        }
        val application = server.application
        val _ = dependencies.eventLogger.launchIn(application)
        val _ = dependencies.records.launchIn(application)
        val _ = dependencies.cartExpiry.launchIn(application)
        val _ = dependencies.reservationExpiry.launchIn(application)
        val _ = dependencies.completionRecovery.launchIn(application)
        val _ = dependencies.searchBuild.launchIn(application)
        val _ = seeding.launchIn(application)
        val _ = dependencies.messaging.launchIn(application)
    }
}

/**
 * Builds a node. Nodes share the topics, the indexes and the photos. Stopping the server closes them
 * all, which hands this node's partitions to the others, and closes [aggregates], [salesReport] and
 * [keycloak].
 *
 * @param kafka the topics
 * @param openSearch where the product search keeps products
 * @param recordIndex where every topic's records are kept, to be found by the work they were written for
 * @param photos where photos' files are kept
 * @param port where the server listens
 * @param sessionKey the secret that seals shoppers' and admins' session cookies, which every node shares
 * @param keycloak the realm that admins sign in to
 * @param shopUrl the shop's address as a browser reaches it, which the realm sends browsers back to
 * @param aggregates what saves everything through Kafka Streams
 * @param salesReport what counts the sales on Kafka Streams
 * @param seed what the shop starts with the first time
 * @param generatedImages where the products' photos come from, where there are any, or null to draw
 * placeholders
 * @param meters where each request is timed, with the JVM's own metrics, which records nothing unless
 * main hands in a registry, as tests needn't
 * @return the node, ready to start
 */
fun commerceNode(
    kafka: KafkaTopics,
    openSearch: OpenSearchIndex,
    recordIndex: OpenSearchRecordIndex,
    photos: S3PhotoStore,
    port: Int,
    sessionKey: SessionKey,
    keycloak: Keycloak,
    shopUrl: String,
    aggregates: StreamsAggregates,
    salesReport: StreamsProductSalesReport,
    seed: Seed = Fixtures.seed,
    generatedImages: GeneratedImages? = null,
    meters: MeterRegistry = CompositeMeterRegistry()
): CommerceNode {
    val topics = topicsOn(kafka)
    val dependencies = Dependencies(
        topics,
        openSearch,
        recordIndex,
        photos,
        aggregates,
        salesReport,
        meters = meters
    )
    val seeder = dependencies.seeder(seed, generatedImages)
    val seeding = PeriodicJob(
        name = SEEDING,
        interval = SEEDING_INTERVAL,
        serviceLog = TopicServiceLog("jobs", topics.operations),
        meters = meters
    ) {
        seeder.seedShop()
    }

    val started = AtomicBoolean()
    val server = embeddedServer(Netty, port = port) {
        correlateRequests()
        refuseUntilStarted { started.get() }
        configureSerialization()
        install(AutoHeadResponse)
        install(MicrometerMetrics) {
            registry = meters
            // Buckets, so Prometheus can work out percentiles across every node
            distributionStatisticConfig = DistributionStatisticConfig.builder().percentilesHistogram(true).build()
        }
        monitor.subscribe(ApplicationStopped) {
            salesReport.close()
            aggregates.close()
            kafka.close()
            openSearch.close()
            recordIndex.close()
            photos.close()
            keycloak.close()
        }

        configureRouting(
            cartService = dependencies.cartService,
            checkoutService = dependencies.checkoutService,
            adminService = dependencies.adminService,
            returnService = dependencies.returnService,
            deadLetterService = dependencies.deadLetterService,
            entityHistoryService = dependencies.entityHistoryService,
            recordService = dependencies.recordService,
            photoService = dependencies.photoService,
            showcaseService = dependencies.showcaseService,
            productFamilyService = dependencies.productFamilyService,
            eventFeed = dependencies.eventFeed,
            sessionKey = sessionKey,
            keycloak = keycloak,
            shopUrl = shopUrl
        )
    }
    return CommerceNode(
        server,
        dependencies,
        seeder,
        seeding,
        aggregates,
        salesReport,
        started
    )
}

/**
 * The environment variable [name], such as OPENSEARCH_URL, which says where one of the servers the
 * application runs on is
 *
 * @throws IllegalStateException if it isn't set, since the application can't run without them
 */
private fun setting(name: String): String =
    System.getenv(name) ?: throw IllegalStateException("$name isn't set. ./start.sh starts Kafka, OpenSearch, SeaweedFS and Keycloak and sets it, with the rest.")

private const val DEFAULT_PORT = 8080

// The client in keycloak/commerce-realm.json
private const val KEYCLOAK_CLIENT_ID = "commerce"

private const val METRICS_PORT_OFFSET = 1000

// How soon a node that takes over the sweeping finishes a seed that stopped part way
private val SEEDING_INTERVAL = 5.seconds

// What seeding is called, as a job and as the actor of what it saves
private const val SEEDING = "seeding"

/** The topics [kafka] holds, as the application's [Topics] */
private fun topicsOn(kafka: KafkaTopics): Topics =
    Topics(
        sales = kafka.sales,
        inventory = kafka.inventory,
        payments = kafka.payments,
        carts = kafka.carts,
        shoppers = kafka.shoppers,
        checkouts = kafka.checkouts,
        orders = kafka.orders,
        products = kafka.products,
        attributes = kafka.attributes,
        productFamilies = kafka.productFamilies,
        showcases = kafka.showcases,
        stock = kafka.stock,
        reservations = kafka.reservations,
        paymentWebhooks = kafka.paymentWebhooks,
        deadLetters = kafka.deadLetters,
        operations = kafka.operations,
        sweeper = kafka.sweeper
    )
