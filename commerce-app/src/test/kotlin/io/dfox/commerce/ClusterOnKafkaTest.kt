package io.dfox.commerce

import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchTestServer
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchIndex
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchConfig
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.published.OrderId
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaTestServer
import io.dfox.commerce.infrastructure.messaging.kafka.KafkaTopics
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsProductSalesReport
import io.dfox.commerce.infrastructure.messaging.StoreClaims
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.infrastructure.store.redis.RedisConfig
import io.dfox.commerce.infrastructure.store.redis.RedisStore
import io.dfox.commerce.infrastructure.store.redis.RedisTestServer
import io.dfox.commerce.infrastructure.StoreCodecs
import io.dfox.commerce.service.now
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.math.BigDecimal
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.io.path.createTempDirectory
import kotlin.uuid.Uuid

/**
 * Nodes as main starts them, on one broker, one Redis and one OpenSearch, each in a container,
 * reaching each other over HTTP. Each test has topics, groups, keys and an index of its own.
 */
class ClusterOnKafkaTest {

    private val kafka = KafkaTestServer.config()

    private val redis = RedisConfig(RedisTestServer.url, prefix = "test-${Uuid.random()}:")

    private val openSearch = OpenSearchConfig(OpenSearchTestServer.url, index = "test-${Uuid.random()}")

    private val running = mutableListOf<CommerceNode>()

    @AfterTest
    fun stopNodes() = running.forEach { it.server.stop(gracePeriodMillis = 0, timeoutMillis = 1000) }

    /**
     * A node, started on a port of its own, which has joined the group that hands out partitions
     * and seeded what it owns. With [streamsSales], its admin reads the sales report on Kafka Streams.
     */
    private suspend fun start(streamsSales: Boolean = false): CommerceNode {
        val port = ServerSocket(0).use { it.localPort }
        val store = RedisStore(redis, StoreCodecs.all)
        val node = commerceNode(
            KafkaTopics.open(kafka, reset = false, StoreClaims(store)),
            store,
            OpenSearchIndex(openSearch, IndexedProductSearch.SORTS),
            port,
            address = "http://localhost:$port",
            aggregates = StreamsAggregates(kafka, createTempDirectory("aggregates")),
            streamsSalesReport = if (streamsSales) StreamsProductSalesReport(kafka, createTempDirectory("product-sales")) else null
        )
        running.add(node)
        node.start()
        return node
    }

    private fun stop(node: CommerceNode) {
        node.server.stop(gracePeriodMillis = 0, timeoutMillis = 1000)
        running.remove(node)
    }

    private val CommerceNode.streams: Set<String>
        get() = dependencies.topics.ownership.owned()?.keys.orEmpty()

    private val every: Set<String>
        get() = running.first().dependencies.topics.carts.streams().toSet()

    /** Waits for [settled], since rebalances and subscriptions take a moment */
    private suspend fun awaitThat(settled: suspend () -> Boolean) =
        withTimeout(60.seconds) {
            while (!settled()) {
                delay(200.milliseconds)
            }
        }

    /** Two nodes that have shared the partitions out between them */
    private suspend fun twoNodes(): Pair<CommerceNode, CommerceNode> {
        val first = start()
        val second = start()
        awaitThat { first.streams.isNotEmpty() && second.streams.isNotEmpty() && first.streams + second.streams == every }
        return first to second
    }

    /** A new cart that [owner] owns, saved through [through] */
    private suspend fun cartOwnedBy(owner: CommerceNode, through: CommerceNode): CartId {
        val carts = through.dependencies.topics.carts
        val cartId = generateSequence { CartId.random() }.first { carts.streamOfKey(it.toString()) in owner.streams }
        through.dependencies.cartRepository.save(Cart.create(cartId, now())).unwrap()
        return cartId
    }

    private val paying = PaymentMethod(FakePaymentProcessor.SUCCEEDS)

    private val client = HttpClient.newHttpClient()

    private suspend fun CommerceNode.address() = "http://localhost:${server.engine.resolvedConnectors().first().port}"

    /** A POST of [body], as JSON, to [path] on this node, as the balancer would send it */
    private suspend fun CommerceNode.post(path: String, body: String = ""): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("${address()}$path"))
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .header("Content-Type", "application/json")
            .build()
        return client.send(request, HttpResponse.BodyHandlers.ofString())
    }

    /** The logs whose saves this node sent to another since the last time its timings were taken */
    private fun CommerceNode.sentSaves(): Set<String> =
        dependencies.topics.timings.take().lines()
            .filter { line -> "sent to another node" in line }
            .map { line -> line.substringBefore(' ') }
            .toSet()

    @Test
    fun testAPurchaseThroughOneNodeOfACartAndStockOnBothIsPaidForAndItsStockSold() = runBlocking {
        val (first, second) = twoNodes()
        val cartId = cartOwnedBy(second, through = first)
        val products = Fixtures.products.take(4).map { first.dependencies.seededProductId(it.sku) }
        products.forEach { product -> val _ = first.dependencies.cartService.addItem(cartId, product, 1).unwrap() }
        val before = products.associateWith { product -> first.dependencies.inventory.findItem(product)?.onHand }

        val checkout = first.dependencies.checkoutService.start(cartId).unwrap().checkout
        val _ = first.dependencies.checkoutService.complete(checkout.id, paying).unwrap()

        assertNotNull(second.dependencies.orderRepository.findById(OrderId(checkout.id.value)))
        // Each product's owner sells its stock once it hears that the checkout was paid for
        awaitThat {
            products.all { product ->
                val item = second.dependencies.inventory.findItem(product)
                item?.reserved == 0 && item.onHand == before.getValue(product)?.minus(1)
            }
        }
    }

    @Test
    fun testNodesReadingTheSalesReportOnKafkaStreamsEachCountAPurchase() = runBlocking {
        val first = start(streamsSales = true)
        val second = start(streamsSales = true)
        awaitThat { first.streams + second.streams == every }
        val cartId = cartOwnedBy(second, through = first)
        val product = first.dependencies.seededProductId(Fixtures.products.first().sku)
        val _ = first.dependencies.cartService.addItem(cartId, product, 2).unwrap()

        val checkout = first.dependencies.checkoutService.start(cartId).unwrap().checkout
        val _ = first.dependencies.checkoutService.complete(checkout.id, paying).unwrap()

        awaitThat {
            listOf(first, second).all { node ->
                node.dependencies.adminService.findSalesSummary().orders == 1 &&
                    node.dependencies.adminService.findSales().items.singleOrNull()?.unitsSold == 2
            }
        }
    }

    @Test
    fun testACheckoutThroughANodeThatDoesntOwnItsCartIsHandledByTheOwnerSoNoneOfItsSavesAreSent() = runBlocking {
        val (first, second) = twoNodes()
        val cartId = cartOwnedBy(second, through = first)
        val _ = first.dependencies.cartService.addItem(cartId, first.dependencies.seededProductId("KIT-1001"), 1).unwrap()
        val stream = first.dependencies.topics.carts.streamOfKey(cartId.toString())
        awaitThat { first.owners.ownerOf(stream) == second.address() }
        val _ = first.dependencies.topics.timings.take()

        val started = first.post("/cart/$cartId/checkout")
        val checkoutId = jacksonObjectMapper().readTree(started.body())["id"].asText()
        val completed = first.post("/checkout/$checkoutId/complete", """{"paymentMethod":"${FakePaymentProcessor.SUCCEEDS}"}""")

        assertEquals(200 to 200, started.statusCode() to completed.statusCode())
        val sent = first.sentSaves()
        assertTrue("carts" !in sent && "checkouts" !in sent, "$sent")
        assertTrue(second.dependencies.topics.timings.take().lines().any { line -> line.startsWith("checkouts") })
    }

    @Test
    fun testANodeThatLeavesHandsItsPartitionsToTheOtherWhichCarriesOnWithItsCarts() = runBlocking {
        val (first, second) = twoNodes()
        val cartId = cartOwnedBy(second, through = second)
        val lamp = first.dependencies.seededProductId("KIT-1001")
        val _ = second.dependencies.cartService.addItem(cartId, lamp, 1).unwrap()

        stop(second)
        awaitThat { first.streams == every }

        val _ = first.dependencies.cartService.addItem(cartId, first.dependencies.seededProductId("KIT-1002"), 1).unwrap()
        val checkout = first.dependencies.checkoutService.start(cartId).unwrap().checkout
        val completed = first.dependencies.checkoutService.complete(checkout.id, paying).unwrap()
        assertEquals(2, completed.checkout.lines.size)
    }

    @Test
    fun testTwoNodesSellingTheLastUnitAtOnceSellItOnce() = runBlocking(Dispatchers.Default) {
        val (first, second) = twoNodes()
        val product = first.dependencies.adminService
            .createProduct(
                sku = "LAST-1",
                texts = mapOf("en" to ProductTextInput("Lamp", "The last lamp")),
                attributes = emptyMap(),
                price = BigDecimal("10.00")
            )
            .unwrap().product.id
        val _ = first.dependencies.adminService.receiveStock(product, 1).unwrap()
        val carts = listOf(cartOwnedBy(first, through = first), cartOwnedBy(second, through = second))
        carts.forEach { cartId -> val _ = first.dependencies.cartService.addItem(cartId, product, 1).unwrap() }

        val started = listOf(first to carts[0], second to carts[1])
            .map { (node, cartId) -> async { node.dependencies.checkoutService.start(cartId) } }
            .awaitAll()

        assertEquals(1, started.count { it.isOk })
        val _ = assertIs<CheckoutServiceError.InsufficientStock>(started.firstNotNullOf { it.getError() })
        assertEquals(1, second.dependencies.inventory.findItem(product)?.reserved)
    }
}
