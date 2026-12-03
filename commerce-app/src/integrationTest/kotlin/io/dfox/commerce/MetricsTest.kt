package io.dfox.commerce

import io.dfox.commerce.http.TestRealm
import io.dfox.commerce.http.testSessionKey
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.seed.Fixtures
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaTestServer
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaTopics
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsProductSalesReport
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchConfig
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchIndex
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchTestServer
import io.dfox.commerce.infrastructure.catalog.photo.s3.S3TestServer
import io.dfox.commerce.service.now
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/**
 * A node's metrics, as main serves them for Prometheus. The dashboard and bench.sh read them by
 * name, so a meter that's renamed or stops being recorded would leave a panel or a column empty
 * without a word. Instead this fails.
 */
class MetricsTest {

    private val kafka = KafkaTestServer.config()

    private val meters = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)

    private val node = commerceNode(
        KafkaTopics.open(kafka, reset = false, meters),
        OpenSearchIndex(OpenSearchConfig(OpenSearchTestServer.url, index = "test-${Uuid.random()}"), IndexedProductSearch.SORTS),
        OpenSearchTestServer.recordIndex(),
        S3TestServer.store(),
        port = freePort(),
        sessionKey = testSessionKey,
        keycloak = TestRealm.keycloak(),
        shopUrl = "http://localhost",
        aggregates = StreamsAggregates(kafka, createTempDirectory("aggregates"), meters = meters),
        salesReport = StreamsProductSalesReport(kafka, createTempDirectory("product-sales"), meters = meters),
        meters = meters
    )

    private val metricsPort = freePort()

    private val metrics = metricsServer(meters, metricsPort)

    private val client = HttpClient.newHttpClient()

    @AfterTest
    fun stop() {
        metrics.stop(gracePeriodMillis = 0, timeoutMillis = 1000)
        node.server.stop(gracePeriodMillis = 0, timeoutMillis = 1000)
    }

    @Test
    fun `metrics have every meter the dashboard and benchmark read`() = runBlocking {
        val _ = metrics.start(wait = false)
        node.start()
        buyOneOfTheFirstProduct()
        val _ = get("http://localhost:${node.server.engine.resolvedConnectors().first().port}/products")

        val wanted = readByDashboardAndBenchmark()
        // Some are only there once a periodic job has run, or a subscription has been given its partitions
        val missing = withTimeoutOrNull(60.seconds) {
            var missing = wanted - namesIn(get("http://localhost:$metricsPort/metrics").body())
            while (missing.isNotEmpty()) {
                delay(500.milliseconds)
                missing = wanted - namesIn(get("http://localhost:$metricsPort/metrics").body())
            }
            missing
        } ?: (wanted - namesIn(get("http://localhost:$metricsPort/metrics").body()))

        assertEquals(emptySet(), missing)
    }

    @Test
    fun `metrics are served on their own port and not the shop's`() = runBlocking {
        val _ = metrics.start(wait = false)
        node.start()

        assertEquals(200, get("http://localhost:$metricsPort/metrics").statusCode())
        assertEquals(404, get("http://localhost:${node.server.engine.resolvedConnectors().first().port}/metrics").statusCode())
    }

    /** Saves a cart, its checkout, an order and a payment, through the services as a route would */
    private suspend fun buyOneOfTheFirstProduct() {
        val dependencies = node.dependencies
        val shopperId = ShopperId.random()
        val _ = dependencies.cartService.createCart(shopperId, signedIn = false).unwrap()
        val product = dependencies.seededProductId(Fixtures.products.first().sku)
        val _ = dependencies.cartService.addItem(shopperId, product, 1).unwrap()
        val checkout = dependencies.checkoutService.start(shopperId).unwrap().checkout
        val _ = dependencies.checkoutService.complete(shopperId, checkout.id, PaymentMethod(FakeProcessorRules.SUCCEEDS)).unwrap()
    }

    private fun get(url: String): HttpResponse<String> =
        client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString())

    /** Every metric the dashboard's queries and bench.sh's name, as Prometheus names them */
    private fun readByDashboardAndBenchmark(): Set<String> {
        val root = File(System.getProperty("commerce.rootDir"))
        val names = listOf("telemetry/grafana/dashboards/commerce.json", "bench.sh")
            .flatMap { path -> METRIC_NAME.findAll(root.resolve(path).readText()).map { it.value } }
            .toSet()
        assertTrue(names.isNotEmpty(), "Found no metric names in the dashboard or bench.sh")
        return names
    }

    /** The name of every series in [scrape], as Prometheus writes it */
    private fun namesIn(scrape: String): Set<String> =
        scrape.lineSequence().filterNot { it.startsWith("#") || it.isBlank() }.map { it.substringBefore('{').substringBefore(' ') }.toSet()

    private companion object {
        // The application's own, Ktor's, Kafka's and the JVM's, which are all the dashboard reads
        val METRIC_NAME = Regex("""\b(commerce|ktor|kafka|jvm|process)_[a-z0-9_]+\b""")

        fun freePort(): Int = ServerSocket(0).use { it.localPort }
    }
}
