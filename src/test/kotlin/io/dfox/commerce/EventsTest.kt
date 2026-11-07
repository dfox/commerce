package io.dfox.commerce

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.ProductTranslations
import io.dfox.commerce.domain.CartCreated
import io.dfox.commerce.domain.CartRepository
import io.dfox.commerce.infrastructure.InMemoryCartRepository
import io.dfox.commerce.infrastructure.InMemoryInventoryRepository
import io.dfox.commerce.domain.InventoryRepository
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Order
import io.dfox.commerce.domain.OrderLine
import io.dfox.commerce.domain.ProductCreated
import io.dfox.commerce.domain.SnapshotUpdates
import io.dfox.commerce.domain.StockReceived
import io.dfox.commerce.service.now
import io.dfox.commerce.service.CartServiceError.CartNotFound
import io.dfox.commerce.service.CartSnapshotsUpdated
import io.dfox.commerce.service.CartServiceError.CartSnapshotUpdatesFailed
import io.dfox.commerce.service.CheckoutServiceError.CheckoutNotFound
import io.dfox.commerce.service.AdminServiceError.ProductNotFound
import io.dfox.commerce.service.CheckoutServiceError.ReservationExpiryFailed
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
import kotlin.uuid.Uuid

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
        val unknown = Uuid.random()

        val cartError = dependencies.cartService.findCart(unknown).getError()
        val checkoutError = dependencies.checkoutService.cancel(unknown).getError()
        val adminError = dependencies.adminService.receiveStock(unknown, 1).getError()

        assertEquals(CartNotFound(unknown), cartError)
        assertEquals(CheckoutNotFound(unknown), checkoutError)
        assertEquals(ProductNotFound(unknown), adminError)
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
        val _ = dependencies.events.await { it is ReservationExpiryFailed }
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
            val marker = CartNotFound(Uuid.random())
            val _ = dependencies.cartService.findCart(marker.cartId).getError()
            dependencies.events.takeWhile { it != marker }.filter { it is CartSnapshotUpdatesFailed }.toList()
        }

        assertEquals(1, received.size)
    }

    @Test
    fun testCarriesOrderEvents() = runBlocking {
        val dependencies = Dependencies()
        val placed = Order.place(
            Uuid.random(),
            Uuid.random(),
            listOf(OrderLine(Uuid.random(), "SKU", ProductTranslations.default("Lamp", "A description").unwrap(), 1, Money.usd(100).unwrap())),
            now()
        )

        dependencies.orderRepository.save(placed).unwrap()

        val _ = dependencies.events.await { it == placed }
    }

    @Test
    fun testBurstOfEventsIsNotLost() = runBlocking {
        val dependencies = Dependencies()
        val productId = Uuid.random()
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
