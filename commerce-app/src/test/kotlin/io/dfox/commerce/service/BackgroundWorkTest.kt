package io.dfox.commerce.service

import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.infrastructure.sales.checkout.InMemoryCheckoutRepository
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.service.sales.cart.CartServiceError.CartSnapshotFailed
import io.dfox.commerce.service.sales.cart.CartServiceError.CartSnapshotUpdatesFailed
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutExpiryFailed
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.sales.cart.SnapshotUpdates
import io.dfox.commerce.infrastructure.sales.cart.InMemoryCartRepository
import io.dfox.commerce.infrastructure.inventory.InMemoryInventoryRepository
import io.dfox.commerce.infrastructure.sales.order.InMemoryOrderRepository
import io.dfox.commerce.infrastructure.catalog.product.InMemoryProductRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.service.sales.cart.CartServiceError
import io.dfox.commerce.service.sales.cart.CartServiceEvent
import io.dfox.commerce.service.sales.cart.CartSnapshotsUpdated
import io.dfox.commerce.service.sales.checkout.CheckoutService
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError
import io.dfox.commerce.service.sales.checkout.CheckoutServiceEvent
import io.dfox.commerce.service.sales.checkout.CheckoutsExpired

class BackgroundWorkTest {

    private val startedAt = Instant.parse("2026-01-01T12:00:00Z")
    private val sweptAt = startedAt + 11.minutes
    private val productRepository = InMemoryProductRepository()
    private val inventoryRepository = InMemoryInventoryRepository()
    private val checkoutRepository = InMemoryCheckoutRepository()
    private val cause = IllegalStateException("Failed")

    private fun cartService(repository: CartRepository) =
        CartService(repository, productRepository, inventoryRepository, checkoutRepository) { startedAt }

    private fun checkoutService(repository: InventoryRepository) =
        CheckoutService(
            cartRepository = InMemoryCartRepository(),
            productRepository,
            inventoryRepository = repository,
            checkoutRepository,
            orderRepository = InMemoryOrderRepository(),
            paymentProcessor = FakePaymentProcessor()
        ) { sweptAt }

    private fun failingCarts(failure: Exception) = object : CartRepository by InMemoryCartRepository() {
        override suspend fun updateSnapshots(): SnapshotUpdates = throw failure
    }

    private fun failingInventory(failure: Exception) = object : InventoryRepository by inventoryRepository {
        override suspend fun expireReservations(at: Instant): Int = throw failure
    }

    @Test
    fun testUpdateSnapshotsReportsHowMany() = runBlocking {
        val repository = InMemoryCartRepository()
        repository.save(Cart.create(CartId.random(), startedAt)).unwrap()
        repository.save(Cart.create(CartId.random(), startedAt)).unwrap()
        val service = cartService(repository)

        assertEquals(listOf<ServiceEvent>(CartSnapshotsUpdated(startedAt, 2)), service.updateSnapshots())
        assertEquals(emptyList(), service.updateSnapshots())
    }

    @Test
    fun testUpdateSnapshotsReportsEachCartThatFailed() = runBlocking {
        val cartId = CartId.random()
        val repository = object : CartRepository by InMemoryCartRepository() {
            override suspend fun updateSnapshots() = SnapshotUpdates(1, mapOf(cartId to cause))
        }

        assertEquals(
            listOf(CartSnapshotsUpdated(startedAt, 1), CartSnapshotFailed(startedAt, cartId, cause)),
            cartService(repository).updateSnapshots()
        )
    }

    @Test
    fun testUpdateSnapshotsReportsFailureRatherThanThrowing() = runBlocking {
        assertEquals(
            listOf<ServiceEvent>(CartSnapshotUpdatesFailed(startedAt, cause)),
            cartService(failingCarts(cause)).updateSnapshots()
        )
    }

    @Test
    fun testUpdateSnapshotsPublishesEachOnOneFlowOnly() = runBlocking {
        val cartId = CartId.random()
        val repository = object : CartRepository by InMemoryCartRepository() {
            override suspend fun updateSnapshots() = SnapshotUpdates(1, mapOf(cartId to cause))
        }
        val service = cartService(repository)

        val _ = service.updateSnapshots()

        assertEquals(listOf<CartServiceEvent>(CartSnapshotsUpdated(startedAt, 1)), service.serviceEvents.replayCache)
        assertEquals(listOf<CartServiceError>(CartSnapshotFailed(startedAt, cartId, cause)), service.errors.replayCache)
    }

    @Test
    fun testUpdateSnapshotsPublishesARunThatFailed() = runBlocking {
        val service = cartService(failingCarts(cause))

        val _ = service.updateSnapshots()

        assertEquals(emptyList(), service.serviceEvents.replayCache)
        assertEquals(listOf<CartServiceError>(CartSnapshotUpdatesFailed(startedAt, cause)), service.errors.replayCache)
    }

    @Test
    fun testARunWithNothingToDoPublishesNothing() = runBlocking {
        val cartService = cartService(InMemoryCartRepository())
        val checkoutService = checkoutService(inventoryRepository)

        val _ = cartService.updateSnapshots()
        val _ = checkoutService.expireReservations()

        assertEquals(emptyList(), cartService.serviceEvents.replayCache)
        assertEquals(emptyList(), cartService.errors.replayCache)
        assertEquals(emptyList(), checkoutService.serviceEvents.replayCache)
        assertEquals(emptyList(), checkoutService.errors.replayCache)
    }

    @Test
    fun testExpireReservationsPublishesAFailureAsAnErrorOnly() = runBlocking {
        val service = checkoutService(failingInventory(cause))

        val _ = service.expireReservations()

        assertEquals(emptyList(), service.serviceEvents.replayCache)
        assertEquals(listOf<CheckoutServiceError>(CheckoutExpiryFailed(sweptAt, cause)), service.errors.replayCache)
    }

    @Test
    fun testUpdateSnapshotsLetsCancellationThrough() = runBlocking {
        val _ = assertFailsWith<CancellationException> {
            cartService(failingCarts(CancellationException("Cancelled"))).updateSnapshots()
        }
    }

    @Test
    fun testExpireReservationsEndsDueCheckoutsReleasesTheirStockAndReportsHowMany() = runBlocking {
        val productId = ProductId.random()
        val reservation = Reservation(
            id = ReservationId.random(),
            holder = "cart-1",
            lines = listOf(ReservationLine(productId, 2)),
            expiresAt = startedAt + 10.minutes
        )
        inventoryRepository.receive(productId, 5, startedAt).unwrap()
        val _ = inventoryRepository.reserve(reservation, startedAt).unwrap()
        val checkoutId = CheckoutId.random()
        checkoutRepository.save(
            Checkout.create(
                checkoutId,
                cartId = CartId.random(),
                cartVersion = 1,
                reservationId = reservation.id,
                lines = listOf(CheckoutLine(productId, 2, Money.usd(1000).unwrap())),
                expiresAt = reservation.expiresAt,
                at = startedAt
            )
        ).unwrap()
        val service = checkoutService(inventoryRepository)

        assertEquals(listOf<ServiceEvent>(CheckoutsExpired(sweptAt, 1)), service.expireReservations())
        assertEquals(listOf<CheckoutServiceEvent>(CheckoutsExpired(sweptAt, 1)), service.serviceEvents.replayCache)
        assertEquals(CheckoutStatus.Ended(EndReason.EXPIRED), checkoutRepository.findById(checkoutId)?.status)
        assertEquals(
            ReservationStatus.Released(ReleaseReason.EXPIRED),
            inventoryRepository.findReservation(reservation.id)?.status
        )
        assertEquals(0, inventoryRepository.findItem(productId)?.reserved)
        assertEquals(emptyList(), service.expireReservations())
    }

    @Test
    fun testExpireReservationsReportsFailureRatherThanThrowing() = runBlocking {
        assertEquals(
            listOf<ServiceEvent>(CheckoutExpiryFailed(sweptAt, cause)),
            checkoutService(failingInventory(cause)).expireReservations()
        )
    }

    @Test
    fun testExpireReservationsLetsCancellationThrough() = runBlocking {
        val _ = assertFailsWith<CancellationException> {
            checkoutService(failingInventory(CancellationException("Cancelled"))).expireReservations()
        }
    }
}
