package io.dfox.commerce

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
import io.dfox.commerce.infrastructure.sales.cart.InMemoryCartRepository
import io.dfox.commerce.infrastructure.inventory.InMemoryInventoryRepository
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.catalog.product.ProductCreated
import io.dfox.commerce.domain.sales.cart.SnapshotUpdates
import io.dfox.commerce.domain.inventory.StockReceived
import io.dfox.commerce.service.now
import io.dfox.commerce.service.sales.cart.CartServiceError.CartRefused
import io.dfox.commerce.service.sales.cart.CartSnapshotsUpdated
import io.dfox.commerce.service.sales.cart.CartServiceError.CartSnapshotUpdatesFailed
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutRefused
import io.dfox.commerce.service.backoffice.AdminServiceError.ProductRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutExpiryFailed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class EventsTest {

    private suspend fun Flow<Any>.await(predicate: (Any) -> Boolean): Any =
        withTimeout(10.seconds) { first(predicate) }

    @Test
    fun testCarriesDomainEventsFromEveryRepository() = runBlocking {
        val events = Dependencies().events

        val _ = events.await { it is CartCreated }
        val _ = events.await { it is StockReceived }
        val _ = events.await { it is ProductCreated }
    }

    @Test
    fun testCarriesErrorsFromEveryService() = runBlocking {
        val dependencies = Dependencies()
        val unknownCart = CartId.random()
        val unknownCheckout = CheckoutId.random()
        val unknownProduct = ProductId.random()

        val cartError = dependencies.cartService.findCart(unknownCart).getError()
        val checkoutError = dependencies.checkoutService.cancel(unknownCheckout).getError()
        val adminError = dependencies.adminService.receiveStock(unknownProduct, 1).getError()

        assertEquals(CartRefused(DomainCartNotFound(unknownCart)), cartError)
        assertEquals(CheckoutRefused(CheckoutNotFound(unknownCheckout)), checkoutError)
        assertEquals(ProductRefused(DomainProductNotFound(unknownProduct)), adminError)
        listOf(cartError, checkoutError, adminError).forEach { error ->
            val _ = dependencies.events.await { it == error }
        }
    }

    @Test
    fun testCarriesEventsFromBackgroundJobs() = runBlocking {
        val dependencies = Dependencies(jobInterval = 1.milliseconds)

        val job = dependencies.cartSnapshotUpdates.launchIn(this)
        val message = dependencies.events.await { it is CartSnapshotsUpdated }
        job.cancel()

        assertEquals(1, (message as CartSnapshotsUpdated).updated)
    }

    @Test
    fun testCarriesErrorsFromBackgroundJobs() = runBlocking {
        val cartRepository = object : CartRepository by InMemoryCartRepository() {
            override suspend fun updateSnapshots(): SnapshotUpdates = throw IllegalStateException("Update failed")
        }
        val inventoryRepository = object : InventoryRepository by InMemoryInventoryRepository() {
            override suspend fun expireReservations(at: Instant): Int = throw IllegalStateException("Sweep failed")
        }
        val dependencies = Dependencies(
            cartRepository = cartRepository,
            inventoryRepository = inventoryRepository,
            jobInterval = 1.milliseconds
        )

        val snapshots = dependencies.cartSnapshotUpdates.launchIn(this)
        val expiry = dependencies.reservationExpiry.launchIn(this)
        val _ = dependencies.events.await { it is CartSnapshotUpdatesFailed }
        val _ = dependencies.events.await { it is CheckoutExpiryFailed }
        snapshots.cancel()
        expiry.cancel()
    }

    @Test
    fun testCarriesABackgroundFailureOnlyOnce() = runBlocking {
        val cartRepository = object : CartRepository by InMemoryCartRepository() {
            override suspend fun updateSnapshots(): SnapshotUpdates = throw IllegalStateException("Update failed")
        }
        val dependencies = Dependencies(cartRepository = cartRepository)

        val _ = dependencies.cartService.updateSnapshots()

        val received = withTimeout(10.seconds) {
            // The later message shows that everything published before it has been seen
            val unknownCart = CartId.random()
            val marker = CartRefused(DomainCartNotFound(unknownCart))
            val _ = dependencies.cartService.findCart(unknownCart).getError()
            dependencies.events.takeWhile { it != marker }.filter { it is CartSnapshotUpdatesFailed }.toList()
        }

        assertEquals(1, received.size)
    }

    @Test
    fun testCarriesOrderEvents() = runBlocking {
        val dependencies = Dependencies()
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

        val _ = dependencies.events.await { it == placed }
    }

    @Test
    fun testBurstOfEventsIsNotLost() = runBlocking {
        val dependencies = Dependencies()
        val productId = ProductId.random()
        val burst = 1000
        val subscribed = CompletableDeferred<Unit>()

        // A replayed stock event from seeding shows that this has subscribed to the stock events
        val received = async(Dispatchers.Default) {
            dependencies.events
                .filter { message ->
                    if (message is StockReceived) {
                        subscribed.complete(Unit)
                    }
                    message is StockReceived && message.productId == productId
                }
                .take(burst)
                .toList()
        }
        withTimeout(10.seconds) { subscribed.await() }

        repeat(burst) {
            dependencies.inventoryRepository.receive(productId, 1, now()).unwrap()
        }

        assertEquals(burst, withTimeout(10.seconds) { received.await() }.size)
    }
}
