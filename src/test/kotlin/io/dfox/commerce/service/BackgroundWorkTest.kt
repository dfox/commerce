package io.dfox.commerce.service

import io.dfox.commerce.infrastructure.FakePaymentProcessor
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.service.CartServiceError.CartSnapshotFailed
import io.dfox.commerce.service.CartServiceError.CartSnapshotUpdatesFailed
import io.dfox.commerce.service.CheckoutServiceError.ReservationExpiryFailed
import io.dfox.commerce.domain.Cart
import io.dfox.commerce.domain.CartRepository
import io.dfox.commerce.domain.InventoryRepository
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.ReleaseReason
import io.dfox.commerce.domain.Reservation
import io.dfox.commerce.domain.ReservationLine
import io.dfox.commerce.domain.ReservationStatus
import io.dfox.commerce.domain.SnapshotUpdates
import io.dfox.commerce.infrastructure.InMemoryCartRepository
import io.dfox.commerce.infrastructure.InMemoryInventoryRepository
import io.dfox.commerce.infrastructure.InMemoryOrderRepository
import io.dfox.commerce.infrastructure.InMemoryProductRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

class BackgroundWorkTest {

    private val startedAt = Instant.parse("2026-01-01T12:00:00Z")
    private val sweptAt = startedAt + 11.minutes
    private val productRepository = InMemoryProductRepository()
    private val inventoryRepository = InMemoryInventoryRepository()
    private val cause = IllegalStateException("Failed")

    private fun cartService(repository: CartRepository) =
        CartService(repository, productRepository, inventoryRepository) { startedAt }

    private fun checkoutService(repository: InventoryRepository) =
        CheckoutService(InMemoryCartRepository(), productRepository, repository, InMemoryOrderRepository(), FakePaymentProcessor()) { sweptAt }

    private fun failingCarts(failure: Exception) = object : CartRepository by InMemoryCartRepository() {
        override suspend fun updateSnapshots(): SnapshotUpdates = throw failure
    }

    private fun failingInventory(failure: Exception) = object : InventoryRepository by inventoryRepository {
        override suspend fun expireReservations(at: Instant): Int = throw failure
    }

    @Test
    fun testUpdateSnapshotsReportsHowMany() = runBlocking {
        val repository = InMemoryCartRepository()
        repository.save(Cart.create(Uuid.random(), startedAt)).unwrap()
        repository.save(Cart.create(Uuid.random(), startedAt)).unwrap()
        val service = cartService(repository)

        assertEquals(listOf<ServiceEvent>(CartSnapshotsUpdated(startedAt, 2)), service.updateSnapshots())
        assertEquals(emptyList(), service.updateSnapshots())
    }

    @Test
    fun testUpdateSnapshotsReportsEachCartThatFailed() = runBlocking {
        val cartId = Uuid.random()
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
        val cartId = Uuid.random()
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
        assertEquals(listOf<CheckoutServiceError>(ReservationExpiryFailed(sweptAt, cause)), service.errors.replayCache)
    }

    @Test
    fun testUpdateSnapshotsLetsCancellationThrough() = runBlocking {
        val _ = assertFailsWith<CancellationException> {
            cartService(failingCarts(CancellationException("Cancelled"))).updateSnapshots()
        }
    }

    @Test
    fun testExpireReservationsReleasesThemAndReportsHowMany() = runBlocking {
        val productId = Uuid.random()
        val reservation = Reservation(
            Uuid.random(),
            Uuid.random(),
            1,
            listOf(ReservationLine(productId, 2, Money.usd(1000).unwrap())),
            startedAt + 10.minutes
        )
        inventoryRepository.receive(productId, 5, startedAt).unwrap()
        val _ = inventoryRepository.reserve(reservation, startedAt).unwrap()
        val service = checkoutService(inventoryRepository)

        assertEquals(listOf<ServiceEvent>(ReservationsExpired(sweptAt, 1)), service.expireReservations())
        assertEquals(listOf<CheckoutServiceEvent>(ReservationsExpired(sweptAt, 1)), service.serviceEvents.replayCache)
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
            listOf<ServiceEvent>(ReservationExpiryFailed(sweptAt, cause)),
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
