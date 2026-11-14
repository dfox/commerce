package io.dfox.commerce.service

import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.reservationRepository
import io.dfox.commerce.infrastructure.paymentProcessor
import io.dfox.commerce.infrastructure.orderRepository
import io.dfox.commerce.infrastructure.checkoutRepository
import io.dfox.commerce.infrastructure.cartRepository
import io.dfox.commerce.infrastructure.attributeRepository
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.catalog.attribute.EventSourcedAttributeRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.storeIn
import io.dfox.commerce.infrastructure.catalog.search.CaughtUpProductSearch
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.infrastructure.sales.checkout.EventSourcedCheckoutRepository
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
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
import io.dfox.commerce.domain.sales.checkout.CheckoutVersionConflict
import com.github.michaelbull.result.Err
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.sales.cart.SnapshotUpdates
import io.dfox.commerce.infrastructure.sales.cart.EventSourcedCartRepository
import io.dfox.commerce.infrastructure.inventory.testInventory
import io.dfox.commerce.infrastructure.sales.order.EventSourcedOrderRepository
import io.dfox.commerce.infrastructure.catalog.product.EventSourcedProductRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.service.sales.cart.CartServiceError
import io.dfox.commerce.service.sales.cart.CartServiceEvent
import io.dfox.commerce.service.sales.cart.CartSnapshotsUpdated
import io.dfox.commerce.service.sales.checkout.CheckoutService
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError
import io.dfox.commerce.service.sales.checkout.CheckoutServiceEvent
import io.dfox.commerce.service.sales.checkout.CheckoutsExpired
import io.dfox.commerce.infrastructure.inventory.failingSweeps
import io.dfox.commerce.service.inventory.Inventory

class BackgroundWorkTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val startedAt = Instant.parse("2026-01-01T12:00:00Z")
    private val sweptAt = startedAt + 11.minutes
    private val productsLog = servers.log(TopicSpecs.products)
    private val productRepository = EventSourcedProductRepository(storeIn(productsLog), servers.store)
    private val productSearch = CaughtUpProductSearch(productsLog, productRepository, servers.searchIndex(IndexedProductSearch.SORTS))
    private val inventory = servers.testInventory()
    private val checkoutRepository = servers.checkoutRepository()
    private val cause = IllegalStateException("Failed")
    private val serviceLog = RecordingServiceLog()

    private fun cartService(repository: CartRepository) =
        CartService(repository, productRepository, servers.attributeRepository(), productSearch, inventory, checkoutRepository, serviceLog) { startedAt }

    private fun checkoutService(
        repository: Inventory,
        checkouts: CheckoutRepository = checkoutRepository
    ) =
        CheckoutService(
            cartRepository = servers.cartRepository(),
            productRepository,
            inventory = repository,
            checkoutRepository = checkouts,
            orderRepository = servers.orderRepository(),
            paymentProcessor = servers.paymentProcessor(),
            serviceLog = serviceLog
        ) { sweptAt }

    private fun failingCarts(failure: Exception) = object : CartRepository by servers.cartRepository() {
        override suspend fun updateSnapshots(): SnapshotUpdates = throw failure
    }

    /** Simulates another request changing [refused] first, so that its expiry is never saved */
    private class RefusingCheckoutRepository(
        private val delegate: CheckoutRepository,
        private val refused: CheckoutId
    ) : CheckoutRepository by delegate {
        override suspend fun save(event: CheckoutEvent) =
            if (event.checkoutId == refused) Err(CheckoutVersionConflict(refused, currentVersion = 1, sequenceNumber = 1)) else delegate.save(event)
    }

    /** A checkout with no stock behind it, due to expire at [expiresAt] */
    private suspend fun startCheckout(expiresAt: Instant = startedAt + 10.minutes): CheckoutId {
        val id = CheckoutId.random()
        checkoutRepository.save(
            Checkout.create(
                id,
                cartId = CartId.random(),
                cartVersion = 1,
                reservationId = ReservationId.random(),
                lines = listOf(CheckoutLine(ProductId.random(), 1, Money.usd(1000).unwrap())),
                expiresAt = expiresAt,
                at = startedAt
            )
        ).unwrap()
        return id
    }

    private fun failingInventory(failure: Exception) = servers.testInventory(reservations = failingSweeps(failure, servers.reservationRepository()))

    @Test
    fun testUpdateSnapshotsReportsHowMany() = runBlocking {
        val repository = servers.cartRepository()
        repository.save(Cart.create(CartId.random(), startedAt)).unwrap()
        repository.save(Cart.create(CartId.random(), startedAt)).unwrap()
        val service = cartService(repository)

        assertEquals(listOf<ServiceEvent>(CartSnapshotsUpdated(startedAt, 2)), service.updateSnapshots())
        assertEquals(emptyList(), service.updateSnapshots())
    }

    @Test
    fun testUpdateSnapshotsReportsEachCartThatFailed() = runBlocking {
        val cartId = CartId.random()
        val repository = object : CartRepository by servers.cartRepository() {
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
    fun testUpdateSnapshotsReportsEachAsAnEventOrAnErrorOnly() = runBlocking {
        val cartId = CartId.random()
        val repository = object : CartRepository by servers.cartRepository() {
            override suspend fun updateSnapshots() = SnapshotUpdates(1, mapOf(cartId to cause))
        }
        val service = cartService(repository)

        val _ = service.updateSnapshots()

        assertEquals(listOf<CartServiceEvent>(CartSnapshotsUpdated(startedAt, 1)), serviceLog.events)
        assertEquals(listOf<CartServiceError>(CartSnapshotFailed(startedAt, cartId, cause)), serviceLog.errors)
    }

    @Test
    fun testUpdateSnapshotsReportsARunThatFailed() = runBlocking {
        val service = cartService(failingCarts(cause))

        val _ = service.updateSnapshots()

        assertEquals(emptyList(), serviceLog.events)
        assertEquals(listOf<CartServiceError>(CartSnapshotUpdatesFailed(startedAt, cause)), serviceLog.errors)
    }

    @Test
    fun testARunWithNothingToDoReportsNothing() = runBlocking {
        val cartService = cartService(servers.cartRepository())
        val checkoutService = checkoutService(inventory)

        val _ = cartService.updateSnapshots()
        val _ = checkoutService.expireReservations()

        assertEquals(emptyList(), serviceLog.events)
        assertEquals(emptyList(), serviceLog.errors)
        assertEquals(emptyList(), serviceLog.events)
        assertEquals(emptyList(), serviceLog.errors)
    }

    @Test
    fun testExpireReservationsReportsAFailureAsAnErrorOnly() = runBlocking {
        val service = checkoutService(failingInventory(cause))

        val _ = service.expireReservations()

        assertEquals(emptyList(), serviceLog.events)
        assertEquals(listOf<CheckoutServiceError>(CheckoutExpiryFailed(sweptAt, cause)), serviceLog.errors)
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
        val reservation = ReservationRequest(
            id = ReservationId.random(),
            holder = "cart-1",
            lines = listOf(ReservationLine(productId, 2)),
            expiresAt = startedAt + 10.minutes
        )
        inventory.receive(productId, 5, startedAt).unwrap()
        val _ = inventory.reserve(reservation, startedAt).unwrap()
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
        val service = checkoutService(inventory)

        assertEquals(listOf<ServiceEvent>(CheckoutsExpired(sweptAt, 1)), service.expireReservations())
        assertEquals(listOf<CheckoutServiceEvent>(CheckoutsExpired(sweptAt, 1)), serviceLog.events)
        assertEquals(CheckoutStatus.Ended(EndReason.EXPIRED), checkoutRepository.findById(checkoutId)?.status)
        assertEquals(
            ReservationStatus.Released(ReleaseReason.EXPIRED),
            inventory.findReservation(reservation.id)?.status
        )
        assertEquals(0, inventory.findItem(productId)?.reserved)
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

    @Test
    fun testExpireReservationsReadsEveryBatchOfDueCheckouts() = runBlocking {
        val ids = List(Page.SIZE * 2 + 1) { startCheckout() }

        assertEquals(listOf<ServiceEvent>(CheckoutsExpired(sweptAt, ids.size)), checkoutService(inventory).expireReservations())
        assertEquals(emptyList(), checkoutRepository.findDue(sweptAt, after = null, Page.SIZE).items)
    }

    @Test
    fun testACheckoutThatCantBeExpiredDoesntHoldUpTheRest() = runBlocking {
        // The soonest to expire, so it's first in the first batch, and stays due after every batch
        val refused = startCheckout(expiresAt = startedAt + 5.minutes)
        repeat(Page.SIZE) { val _ = startCheckout() }
        val service = checkoutService(inventory, RefusingCheckoutRepository(checkoutRepository, refused))

        // Rereading the refused checkout instead of moving past it would never finish
        val events = withTimeout(10.seconds) { service.expireReservations() }

        assertEquals(listOf<ServiceEvent>(CheckoutsExpired(sweptAt, Page.SIZE)), events)
        assertEquals(listOf(refused), checkoutRepository.findDue(sweptAt, after = null, Page.SIZE).items.map { it.id })
    }
}
