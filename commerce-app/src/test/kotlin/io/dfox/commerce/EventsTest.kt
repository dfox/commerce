package io.dfox.commerce

import io.dfox.commerce.infrastructure.messaging.topics
import io.dfox.commerce.infrastructure.cartRepository
import io.dfox.commerce.infrastructure.reservationRepository
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.checkout.CheckoutNotFound
import io.dfox.commerce.domain.catalog.product.ProductNotFound as DomainProductNotFound
import io.dfox.commerce.domain.sales.cart.CartNotFound as DomainCartNotFound
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.OrderId
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.sales.cart.CartCreated
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.infrastructure.sales.cart.EventSourcedCartRepository
import io.dfox.commerce.infrastructure.inventory.testInventory
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.cart.SnapshotUpdates
import io.dfox.commerce.service.now
import io.dfox.commerce.service.sales.cart.CartServiceError.CartRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutRefused
import io.dfox.commerce.service.backoffice.AdminServiceError.ProductRefused
import kotlinx.coroutines.flow.first
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.types
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.toList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartCursor
import io.dfox.commerce.infrastructure.inventory.failingSweeps

/** What reaches the topics once [Dependencies] has wired everything together */
class EventsTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    /** Waits until [log] has a record of [type], as one written in the background will */
    private suspend fun EventLog<*>.await(type: String) =
        withTimeout(10.seconds) {
            while (type !in types()) {
                delay(5)
            }
        }

    @Test
    fun testEveryRepositorysEventsReachItsTopic() = runBlocking {
        val dependencies = servers.dependencies().seeded()
        val _ = dependencies.cartService.createCart().unwrap()

        dependencies.messaging.runUntilSettled()

        assertEquals(listOf("CartCreated"), dependencies.topics.carts.types())
        assertTrue("StockReceived" in dependencies.topics.stock.types())
        assertTrue("ProductCreated" in dependencies.topics.products.types())
    }

    @Test
    fun testOrderEventsReachTheirTopicAndSalesTopic() = runBlocking {
        val dependencies = servers.dependencies().seeded()
        val placed = Order.place(
            id = OrderId.random(),
            cartId = CartId.random(),
            lines = listOf(
                OrderLine(
                    productId = ProductId.random(),
                    sku = sku("SKU"),
                    translations = ProductTranslations.default("Lamp", "A description").unwrap(),
                    quantity = 1,
                    unitPrice = Money.usd(100).unwrap()
                )
            ),
            captureId = "cap_test",
            placedAt = now()
        )

        dependencies.orderRepository.save(placed).unwrap()
        dependencies.messaging.runUntilSettled()

        assertEquals(listOf("OrderPlaced"), dependencies.topics.orders.types())
        assertEquals(listOf("SaleRecorded"), dependencies.topics.sales.types())
    }

    @Test
    fun testEveryServicesErrorsReachTheOperationsTopicUnderItsName() = runBlocking {
        val dependencies = servers.dependencies().seeded()
        val unknownCart = CartId.random()
        val unknownCheckout = CheckoutId.random()
        val unknownProduct = ProductId.random()

        val cartError = dependencies.cartService.findCart(unknownCart).getError()
        val checkoutError = dependencies.checkoutService.cancel(unknownCheckout).getError()
        val adminError = dependencies.adminService.receiveStock(unknownProduct, 1).getError()

        assertEquals(CartRefused(DomainCartNotFound(unknownCart)), cartError)
        assertEquals(CheckoutRefused(CheckoutNotFound(unknownCheckout)), checkoutError)
        assertEquals(ProductRefused(DomainProductNotFound(unknownProduct)), adminError)
        val records = dependencies.topics.operations.readAll().toList()
        assertEquals(setOf("cart", "checkout", "admin"), records.map { it.key }.toSet())
        assertEquals(listOf("CartRefused", "CheckoutRefused", "ProductRefused"), dependencies.topics.operations.types().sorted())
    }

    @Test
    fun testEventsFromBackgroundJobsReachTheOperationsTopic() = runBlocking {
        val dependencies = Dependencies(
            topics = servers.topics(),
            store = servers.store,
            searchIndex = servers.searchIndex(IndexedProductSearch.SORTS),
            jobInterval = 1.milliseconds
        ).seeded()
        val _ = dependencies.cartService.createCart().unwrap()

        val job = dependencies.cartSnapshotUpdates.launchIn(this)
        dependencies.topics.operations.await("CartSnapshotsUpdated")
        job.cancel()
    }

    @Test
    fun testErrorsFromBackgroundJobsReachTheOperationsTopic() = runBlocking {
        val cartRepository = object : CartRepository by servers.cartRepository() {
            override suspend fun updateSnapshots(): SnapshotUpdates = throw IllegalStateException("Update failed")

            override suspend fun findDue(at: Instant, after: CartCursor?, size: Int): Page<Cart, CartCursor> =
                throw IllegalStateException("Sweep failed")
        }
        val dependencies = Dependencies(
            topics = servers.topics(),
            store = servers.store,
            searchIndex = servers.searchIndex(IndexedProductSearch.SORTS),
            cartRepository = cartRepository,
            reservationRepository = failingSweeps(IllegalStateException("Sweep failed"), servers.reservationRepository()),
            jobInterval = 1.milliseconds,
            cartExpiryInterval = 1.milliseconds
        ).seeded()

        val snapshots = dependencies.cartSnapshotUpdates.launchIn(this)
        val cartExpiry = dependencies.cartExpiry.launchIn(this)
        val expiry = dependencies.reservationExpiry.launchIn(this)
        dependencies.topics.operations.await("CartSnapshotUpdatesFailed")
        dependencies.topics.operations.await("CartExpiryFailed")
        dependencies.topics.operations.await("CheckoutExpiryFailed")
        snapshots.cancel()
        cartExpiry.cancel()
        expiry.cancel()
    }

    @Test
    fun testABackgroundFailureIsReportedOnce() = runBlocking {
        val cartRepository = object : CartRepository by servers.cartRepository() {
            override suspend fun updateSnapshots(): SnapshotUpdates = throw IllegalStateException("Update failed")
        }
        val dependencies = Dependencies(
            topics = servers.topics(),
            store = servers.store,
            searchIndex = servers.searchIndex(IndexedProductSearch.SORTS),
            cartRepository = cartRepository
        ).seeded()

        val _ = dependencies.cartService.updateSnapshots()

        assertEquals(listOf("CartSnapshotUpdatesFailed"), dependencies.topics.operations.types())
    }

    @Test
    fun testABurstOfEventsIsNotLost() = runBlocking {
        val dependencies = servers.dependencies().seeded()
        val productId = ProductId.random()
        val burst = 1000

        repeat(burst) {
            dependencies.inventory.receive(productId, 1, now()).unwrap()
        }
        dependencies.messaging.runUntilSettled()

        assertEquals(burst, dependencies.topics.stock.readAll().toList().count { it.key == productId.toString() })
    }

    @Test
    fun testTheFeedStartsWithRecentEventsFromItsTopic() = runBlocking {
        val dependencies = servers.dependencies().seeded()
        val _ = dependencies.cartService.createCart().unwrap()

        dependencies.messaging.runUntilSettled()

        val _ = assertIs<CartCreated>(withTimeout(10.seconds) { dependencies.eventFeed.carts().first() })
    }
}
