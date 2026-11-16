package io.dfox.commerce.infrastructure.cluster

import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.messaging.topics
import io.dfox.commerce.infrastructure.TestServers
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.get
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.Dependencies
import io.dfox.commerce.Fixtures
import io.dfox.commerce.seededProductId
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartItemAdded
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.messaging.Topics
import io.dfox.commerce.infrastructure.messaging.types
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import io.dfox.commerce.service.backoffice.AdminServiceError
import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.service.now
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError
import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Two nodes in one process, sharing the topics and the store, each owning one of the topics' two
 * partitions, and reaching each other without HTTP
 */
class ClusterTest {

    /** Reaches a node by calling its requests directly, as if over HTTP */
    private class InProcessTransport : NodeTransport {
        val nodes = ConcurrentHashMap<String, NodeRequests>()

        // Each request as the node it went to, its path and its body
        val sent = ConcurrentLinkedQueue<Triple<String, String, String>>()

        override suspend fun post(address: String, path: String, body: ByteArray): NodeAnswer? {
            sent.add(Triple(address, path, String(body)))
            return nodes[address]?.answer(path, body)
        }
    }

    /** A node that owns only [streams], each claimed with the epoch given, which it holds while it owns it */
    private class Owning(@Volatile var streams: Map<String, Long>) : Ownership {
        override fun owned(): Map<String, Long> = streams

        override suspend fun holds(stream: String, epoch: Long): Boolean = streams[stream] == epoch
    }

    // Two partitions, one for each node
    private val servers = TestServers(partitions = 2)

    @AfterTest
    fun closeServers() = servers.close()

    private val shared = servers.topics()
    private val store = servers.store

    // One index for both, as nodes share OpenSearch, since each only indexes the streams it owns
    private val searchIndex = servers.searchIndex(IndexedProductSearch.SORTS)
    private val transport = InProcessTransport()

    private val firstOwns = Owning(mapOf("p0" to 1))
    private val secondOwns = Owning(mapOf("p1" to 1))

    /** The topics as a node that owns what [ownership] says sees them */
    private fun topicsFor(ownership: Ownership, owners: StreamOwners) =
        Topics(
            sales = shared.sales,
            inventory = shared.inventory,
            payments = shared.payments,
            carts = shared.carts,
            checkouts = shared.checkouts,
            orders = shared.orders,
            products = shared.products,
            attributes = shared.attributes,
            stock = shared.stock,
            reservations = shared.reservations,
            paymentWebhooks = shared.paymentWebhooks,
            deadLetters = shared.deadLetters,
            operations = shared.operations,
            ownership = ownership,
            nodes = ClusterNodes(owners, transport)
        )

    /** A node that answers the others, as one does once its server has started, but hasn't seeded yet */
    private fun node(address: String, ownership: Ownership): Dependencies {
        val owners = StreamOwners(ownership, store, address)
        runBlocking { owners.register() }
        // Both save through the same aggregates, as nodes share Streams
        return Dependencies(topics = topicsFor(ownership, owners), store = store, searchIndex = searchIndex, aggregates = servers.aggregates)
            .also { node -> transport.nodes[address] = node.nodeRequests }
    }

    /**
     * Both nodes, seeded side by side as nodes starting together are. Each may need the other to
     * answer while it seeds, which it does, since it was made first. Then their subscriptions run,
     * as they do once a node has started, which index what one node seeded after the other built
     * the search.
     */
    private fun start(): List<Dependencies> {
        val nodes = listOf(node("first", firstOwns), node("second", secondOwns))
        runBlocking(Dispatchers.Default) {
            nodes.map { node -> async { node.seedShop() } }.awaitAll()
            settle(nodes)
        }
        return nodes
    }

    private val nodes = start()

    private val first = nodes[0]
    private val second = nodes[1]

    /**
     * Runs both nodes' subscriptions until neither has anything left. Each handles its own streams,
     * and an event one handles can lead to one the other handles, so they take turns a few times.
     */
    private suspend fun settle(nodes: List<Dependencies> = this.nodes) {
        repeat(SETTLING_ROUNDS) {
            nodes.forEach { node -> node.messaging.runUntilSettled() }
        }
    }

    /** A sale of one [productId] for $10, whose key lands in [stream] */
    private fun saleIn(stream: String, productId: ProductId): SaleRecorded {
        val total = Money.usd(1000).unwrap()
        return generateSequence { SaleRecorded(OrderId.random(), lines = listOf(SalesLine(productId, 1, total)), total) }
            .first { sale -> shared.sales.streamOf(sale) == stream }
    }

    /** A cart whose key lands in [stream], which only its owner saves */
    private fun cartIn(stream: String): CartId =
        generateSequence { CartId.random() }.first { shared.carts.streamOfKey(it.toString()) == stream }

    @Test
    fun testACartTheOtherNodeOwnsIsSavedThereAndReadOnBoth() = runBlocking {
        val cartId = cartIn("p1")

        first.cartRepository.save(Cart.create(cartId, now())).unwrap()

        assertEquals(cartId, first.cartRepository.findCart(cartId)?.id)
        assertEquals(cartId, second.cartRepository.findCart(cartId)?.id)
    }

    @Test
    fun testWhatTheOwnerRefusesComesBackAsTheSameError() = runBlocking {
        val cartId = cartIn("p1")
        first.cartRepository.save(Cart.create(cartId, now())).unwrap()
        val lamp = first.seededProductId(Fixtures.products.first().sku)
        val stale = CartItemAdded(cartId, sequenceNumber = 5, createdAt = now(), productId = lamp, productVersion = 0, quantity = 1)

        val error = first.cartRepository.save(stale).getError()

        assertEquals(CartVersionConflict(cartId, currentVersion = 0, sequenceNumber = 5), error)
    }

    @Test
    fun testAPurchaseThroughOneNodeOfEntitiesOnBothIsCompletedAndItsStockSold() = runBlocking {
        val cartId = cartIn("p1")
        // Products seeded on both nodes
        val products = Fixtures.products.take(4).map { first.seededProductId(it.sku) }
        first.cartRepository.save(Cart.create(cartId, now())).unwrap()
        products.forEach { product -> val _ = first.cartService.addItem(cartId, product, 1).unwrap() }
        val before = products.associateWith { product -> first.inventory.findItem(product)?.onHand }

        val checkout = first.checkoutService.start(cartId).unwrap().checkout
        val completed = first.checkoutService.complete(checkout.id, PaymentMethod(FakeProcessorRules.SUCCEEDS)).unwrap()
        settle()

        assertEquals(CheckoutStatus.Completed, completed.checkout.status)
        assertEquals(checkout.id.value, second.orderRepository.findPage(after = null, Page.SIZE).items.single().id.value)
        products.forEach { product ->
            val item = second.inventory.findItem(product)
            assertEquals(before.getValue(product)?.minus(1), item?.onHand)
            assertEquals(0, item?.reserved)
        }
    }

    @Test
    fun testASaveSentToANodeThatNoLongerOwnsTheStreamIsAskedOfItsNewOwner() = runBlocking {
        val cartId = cartIn("p1")
        // The second node hands p1 to the first, which hasn't told the other yet
        secondOwns.streams = emptyMap()

        val saving = async { first.cartRepository.save(Cart.create(cartId, now())) }
        firstOwns.streams = mapOf("p0" to 1, "p1" to 2)
        StreamOwners(firstOwns, store, "first").register()

        saving.await().unwrap()
        val _ = assertIs<Cart>(second.cartRepository.findCart(cartId))
    }

    @Test
    fun testEachNewIdIsKeptWithItsKeySoOneNodeSavesThemAll() {
        val sku = sku("NEW-1")
        val cartId = CartId.random()

        assertEquals(shared.products.streamOfKey(sku.value), shared.products.streamOfKey(first.productRepository.newId(sku).toString()))
        assertEquals(shared.checkouts.streamOfKey(cartId.toString()), shared.checkouts.streamOfKey(first.checkoutRepository.newId(cartId).toString()))
        assertEquals(shared.reservations.streamOfKey("cart-1"), shared.reservations.streamOfKey(first.reservationRepository.newId("cart-1").toString()))
        assertEquals(
            shared.deadLetters.streamOfKey("inventory-from-sales"),
            shared.deadLetters.streamOfKey(first.deadLetterRepository.newId("inventory-from-sales").toString())
        )
    }

    @Test
    fun testTwoNodesCreatingProductsWithTheSameSkuAtOnceCreateOne() = runBlocking(Dispatchers.Default) {
        repeat(5) { round ->
            val created = listOf(first, second).map { node ->
                async {
                    node.adminService.createProduct(
                        sku = "RACE-$round",
                        texts = mapOf("en" to ProductTextInput("Lamp", "A lamp")),
                        attributes = emptyMap(),
                        price = BigDecimal("10.00")
                    )
                }
            }.awaitAll()

            assertEquals(1, created.count { it.isOk })
            val refused = assertIs<AdminServiceError.ProductRefused>(created.firstNotNullOf { it.getError() })
            assertEquals(DuplicateSku(sku("RACE-$round")), refused.error)
        }
    }

    @Test
    fun testTwoNodesStartingACheckoutOfOneCartAtOnceHoldItsStockOnce() = runBlocking(Dispatchers.Default) {
        val lamp = first.seededProductId(Fixtures.products.first().sku)
        repeat(5) {
            val cartId = cartIn("p0")
            first.cartRepository.save(Cart.create(cartId, now())).unwrap()
            val _ = first.cartService.addItem(cartId, lamp, 1).unwrap()
            val reservedBefore = first.inventory.findItem(lamp)?.reserved ?: 0

            val started = listOf(first, second).map { node -> async { node.checkoutService.start(cartId) } }.awaitAll()

            // The one that loses the race finds the winner's checkout, or is asked to try again
            assertEquals(1, started.mapNotNull { it.get()?.checkout?.id }.toSet().size)
            started.mapNotNull { it.getError() }.forEach { error -> val _ = assertIs<CheckoutServiceError.CheckoutStarting>(error) }
            assertEquals(reservedBefore + 1, first.inventory.findItem(lamp)?.reserved)
        }
    }

    @Test
    fun testTheNodeThatOwnsP0CountsEverySaleAndMakesARebuildAskedOfAnother() = runBlocking {
        val lamp = ProductId.random()
        val _ = shared.sales.publish(saleIn("p0", lamp))
        val _ = shared.sales.publish(saleIn("p1", lamp))
        settle()

        // The first node counted the sale in p1 too, and either node reads what it counted
        assertEquals(2, unitsSold(second, lamp))
        transport.sent.clear()

        val summary = second.productSales.rebuild()

        assertEquals(listOf(Triple("first", "rebuild/product-sales", "p0")), transport.sent.toList())
        assertEquals(2, summary.orders)
        assertEquals(2, unitsSold(first, lamp))
    }

    private suspend fun unitsSold(node: Dependencies, productId: ProductId): Int? =
        node.productSales.findPage(after = null, size = Page.SIZE).items.singleOrNull { it.productId == productId }?.unitsSold

    @Test
    fun testNodesStartingAgainTogetherFindTheShopTheySeededWithoutWaitingForEachOther() = runBlocking {
        // The nodes that seeded it have stopped. Seeding again tries every attribute, some of
        // which the other node owns and saves, so each new node needs the other to answer.
        transport.nodes.clear()
        val again = start()

        val skus = again[0].adminService.findProducts(SortLanguage.ENGLISH).items.map { it.product.sku.value }
        assertEquals(Fixtures.products.map { it.sku }.sorted(), skus.sorted())
        assertEquals(Fixtures.products.size, shared.products.types().count { it == "ProductCreated" })
    }

    private companion object {
        // A purchase's events cross between the nodes no more than this many times
        const val SETTLING_ROUNDS = 3
    }
}
