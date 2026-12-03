package io.dfox.commerce

import io.dfox.commerce.domain.sales.shopper.Shopper
import io.dfox.commerce.domain.sales.shopper.ShopperId
import kotlin.time.Duration.Companion.days
import io.dfox.commerce.infrastructure.messaging.topics
import io.dfox.commerce.infrastructure.cartRepository
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.OrderId
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.sales.cart.CartCreated
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.service.now
import kotlinx.coroutines.flow.first
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.types
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.toList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import io.dfox.commerce.domain.sales.cart.Cart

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
    fun `every repository's events reach its topic`() = runBlocking {
        val dependencies = servers.dependencies().seeded()
        val _ = dependencies.cartService.createCart(ShopperId.random(), signedIn = false).unwrap()

        dependencies.messaging.runUntilSettled()

        assertEquals(listOf("CartCreated"), dependencies.topics.carts.types())
        assertEquals(listOf("ShopperCreated"), dependencies.topics.shoppers.types())
        assertTrue("StockReceived" in dependencies.topics.stock.types())
        assertTrue("ProductCreated" in dependencies.topics.products.types())
    }

    @Test
    fun `order events reach their topic and sales topic`() = runBlocking {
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
                    unitPrice = Money.usd(100).unwrap(),
                    photo = null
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
    fun `events from background jobs reach the operations topic, and an expired cart's anonymous shopper leaves`() = runBlocking {
        val dependencies = Dependencies(
            topics = servers.topics(),
            searchIndex = servers.searchIndex(IndexedProductSearch.SORTS),
            recordIndex = servers.recordIndex(),
            photoStore = servers.photoStore,
            aggregates = servers.aggregates,
            salesReport = servers.salesReport,
            cartExpiryInterval = 1.milliseconds
        ).seeded()
        // An anonymous shopper's cart, left alone long enough to expire
        val shopperId = ShopperId.random()
        val made = Cart.create(CartId.random(), shopperId, now() - Cart.EXPIRES_AFTER - 1.days)
        dependencies.cartRepository.save(made).unwrap()
        dependencies.shopperRepository.save(Shopper.create(shopperId, made.id, made.createdAt, signedIn = false)).unwrap()

        val job = dependencies.cartExpiry.launchIn(this)
        dependencies.topics.operations.await("CartsExpired")
        job.cancel()

        assertNull(dependencies.shopperRepository.findShopper(shopperId))
        assertEquals(listOf("ShopperCreated", "ShopperLeft"), dependencies.topics.shoppers.types())
    }

    @Test
    fun `a burst of events is not lost`() = runBlocking {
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
    fun `the feed starts with recent events from its topic`() = runBlocking {
        val dependencies = servers.dependencies().seeded()
        val _ = dependencies.cartService.createCart(ShopperId.random(), signedIn = false).unwrap()

        dependencies.messaging.runUntilSettled()

        val _ = assertIs<CartCreated>(withTimeout(10.seconds) { dependencies.eventFeed.carts().first() }.event)
    }
}
