package io.dfox.commerce

import io.dfox.commerce.http.TestRealm
import io.dfox.commerce.http.testSessionKey
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.seed.Fixtures
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchTestServer
import io.dfox.commerce.infrastructure.catalog.photo.s3.S3PhotoStore
import io.dfox.commerce.infrastructure.catalog.photo.s3.S3TestServer
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchIndex
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchRecordIndex
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchConfig
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaTestServer
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaTopics
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsProductSalesReport
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import io.dfox.commerce.service.now
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.ServerSocket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.io.path.createTempDirectory
import kotlin.uuid.Uuid

/**
 * Nodes as main starts them, on one broker and one OpenSearch, each in a container,
 * reaching each other over HTTP. Each test has topics, groups, keys and an index of its own.
 */
class ClusterOnKafkaTest {

    private val kafka = KafkaTestServer.config()

    private val openSearch = OpenSearchConfig(OpenSearchTestServer.url, index = "test-${Uuid.random()}", records = "test-records-${Uuid.random()}")
    private val photos = S3TestServer.config(bucket = "test-${Uuid.random()}")

    private val running = mutableListOf<CommerceNode>()

    @AfterTest
    fun stopNodes() = running.forEach { it.server.stop(gracePeriodMillis = 0, timeoutMillis = 1000) }

    /**
     * A node, started on a port of its own, which has joined the group that picks the sweeper, and
     * seeded the shop if it sweeps
     */
    private suspend fun start(): CommerceNode {
        val port = ServerSocket(0).use { it.localPort }
        val node = commerceNode(
            KafkaTopics.open(kafka, reset = false),
            OpenSearchIndex(openSearch, IndexedProductSearch.SORTS),
            OpenSearchRecordIndex(openSearch),
            S3PhotoStore(photos),
            port,
            testSessionKey,
            TestRealm.keycloak(),
            shopUrl = "http://localhost:$port",
            aggregates = StreamsAggregates(kafka, createTempDirectory("aggregates")),
            salesReport = StreamsProductSalesReport(kafka, createTempDirectory("product-sales"))
        )
        running.add(node)
        node.start()
        return node
    }

    private fun stop(node: CommerceNode) {
        node.server.stop(gracePeriodMillis = 0, timeoutMillis = 1000)
        running.remove(node)
    }

    /** Waits for [settled], since rebalances and subscriptions take a moment */
    private suspend fun awaitThat(settled: suspend () -> Boolean) =
        withTimeout(60.seconds) {
            while (!settled()) {
                delay(200.milliseconds)
            }
        }

    /** Two nodes, which Kafka Streams shares the aggregates' partitions out between */
    private suspend fun twoNodes(): Pair<CommerceNode, CommerceNode> = start() to start()

    /** A new shopper, with a cart saved through [through] */
    private suspend fun newShopper(through: CommerceNode): ShopperId {
        val shopperId = ShopperId.random()
        val _ = through.dependencies.cartService.createCart(shopperId, signedIn = false).unwrap()
        return shopperId
    }

    private val paying = PaymentMethod(FakeProcessorRules.SUCCEEDS)

    @Test
    fun `a purchase through one node of a cart and stock on both is paid for and its stock sold`() = runBlocking {
        val (first, second) = twoNodes()
        val shopperId = newShopper(through = first)
        val products = Fixtures.products.take(4).map { first.dependencies.seededProductId(it.sku) }
        products.forEach { product -> val _ = first.dependencies.cartService.addItem(shopperId, product, 1).unwrap() }
        val before = products.associateWith { product -> first.dependencies.inventoryRepository.findItem(product)?.onHand }

        val checkout = first.dependencies.checkoutService.start(shopperId).unwrap().checkout
        val _ = first.dependencies.checkoutService.complete(shopperId, checkout.id, paying).unwrap()

        assertNotNull(second.dependencies.orderRepository.findById(OrderId(checkout.id.value)))
        // Each product's owner sells its stock once it hears that the checkout was paid for
        awaitThat {
            products.all { product ->
                val item = second.dependencies.inventoryRepository.findItem(product)
                item?.reserved == 0 && item.onHand == before.getValue(product)?.minus(1)
            }
        }
    }

    @Test
    fun `nodes reading the sales report on Kafka Streams each count a purchase`() = runBlocking {
        val (first, second) = twoNodes()
        val shopperId = newShopper(through = first)
        val product = first.dependencies.seededProductId(Fixtures.products.first().sku)
        val _ = first.dependencies.cartService.addItem(shopperId, product, 2).unwrap()

        val checkout = first.dependencies.checkoutService.start(shopperId).unwrap().checkout
        val _ = first.dependencies.checkoutService.complete(shopperId, checkout.id, paying).unwrap()

        awaitThat {
            listOf(first, second).all { node ->
                node.dependencies.adminService.findSalesSummary().orders == 1 &&
                    node.dependencies.adminService.findSales().items.singleOrNull()?.unitsSold == 2
            }
        }
    }

    @Test
    fun `a node that leaves hands its partitions to the other which carries on with its carts`() = runBlocking {
        val (first, second) = twoNodes()
        val shopperId = newShopper(through = second)
        val lamp = first.dependencies.seededProductId("KIT-1001")
        val _ = second.dependencies.cartService.addItem(shopperId, lamp, 1).unwrap()

        stop(second)

        val _ = first.dependencies.cartService.addItem(shopperId, first.dependencies.seededProductId("KIT-1002"), 1).unwrap()
        val checkout = first.dependencies.checkoutService.start(shopperId).unwrap().checkout
        val completed = first.dependencies.checkoutService.complete(shopperId, checkout.id, paying).unwrap()
        assertEquals(2, completed.checkout.lines.size)
    }
}
