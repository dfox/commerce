package io.dfox.commerce.service.sales.checkout

import io.dfox.commerce.infrastructure.messaging.kafka.sales.shopper.StreamsShopperRepository
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.shopper.Shopper
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.attribute.StreamsAttributeRepository
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.family.StreamsProductFamilyRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.cart.StreamsCartRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.checkout.StreamsCheckoutRepository
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsDeadLetterRepository
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.StreamsInventoryRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.order.StreamsOrderRepository
import io.dfox.commerce.infrastructure.messaging.kafka.payments.StreamsPaymentProcessor
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.product.StreamsProductRepository
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.StreamsReservationRepository
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.StreamsRestockRepository
import io.dfox.commerce.infrastructure.messaging.kafka.TestLogs
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.service.catalog.search.ProductSearch
import io.mockk.mockk
import kotlin.test.AfterTest
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.infrastructure.payments.sent
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.infrastructure.messaging.Messaging
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.service.inventory.InventoryService
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import com.github.michaelbull.result.Ok
import io.dfox.commerce.domain.sales.checkout.*
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.infrastructure.payments.succeedingCard
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.*
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartCheckedOut
import io.dfox.commerce.domain.sales.cart.CartCheckoutStarted
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.cart.CartItemAdded
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.sales.cart.CartRepositoryError
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.catalog.product.saveNew
import io.dfox.commerce.domain.payments.PaymentCaptured
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.service.sales.cart.CartServiceError
import io.dfox.commerce.domain.Page
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.domain.inventory.ReservationRepository
import io.dfox.commerce.domain.inventory.ReservationEvent
import io.dfox.commerce.domain.inventory.ReservationRepositoryError
import io.dfox.commerce.domain.inventory.ReservationRequested

import io.dfox.commerce.service.ServiceEvent

/**
 * Checkout as a process across the real repositories, inventory and processor: requests that
 * race, and what's left when a request stops part way. What one request does with each answer
 * it's given is tested with mocks, in commerce-core's CheckoutServiceTest.
 */
class CheckoutProcessTest {

    private val logs = TestLogs(partitions = 1)
    private val aggregates = logs.aggregates()

    @AfterTest
    fun closeLogs() = logs.close()

    private val cartId = CartId.random()
    private val shopperId = ShopperId.random()
    private val productA = ProductId.random()
    private val productB = ProductId.random()
    private val holdDuration = 10.minutes
    private val startedAt = Instant.parse("2026-01-01T12:00:00Z")
    private val afterExpiry = startedAt + holdDuration + 1.minutes
    private var time = startedAt

    private val productRepository = StreamsProductRepository(aggregates)
    // Changing a cart never searches, so the cart service only needs a stand-in for the search
    private val productSearch = mockk<ProductSearch>()
    private val items = StreamsInventoryRepository(aggregates)
    private val reservations = StreamsReservationRepository(aggregates)
    private val inventory = Inventory(items, reservations, StreamsRestockRepository(aggregates)) { time }
    private val salesLog = logs.log(TopicSpecs.sales)
    private val checkoutRepository = StreamsCheckoutRepository(aggregates)
    private val serviceLog = RecordingServiceLog()

    /** How inventory sells paid-for stock: it hears of each paid checkout through sales' log */
    private val inventoryReactions = Messaging(
        subscriptions = listOf(
            Subscription("inventory-from-sales", salesLog, serviceLog) { event ->
                InventoryService(inventory, serviceLog) { time }.handle(event)
            }
        ),
        deadLetters = StreamsDeadLetterRepository(aggregates)
    )
    private val orderRepository = StreamsOrderRepository(aggregates)
    private val webhooks = logs.log(TopicSpecs.paymentWebhooks)
    private val paymentProcessor = StreamsPaymentProcessor(aggregates)
    private val cartRepository = InterleavingCartRepository(StreamsCartRepository(aggregates))
    private val shopperRepository = StreamsShopperRepository(aggregates)
    private val service = CheckoutService(
        cartRepository,
        shopperRepository,
        productRepository,
        inventory,
        checkoutRepository,
        orderRepository,
        paymentProcessor,
        holdDuration,
        serviceLog = serviceLog
    ) { time }

    /** Runs an action just before the next save, as if something happened during completion */
    private class InterleavingCartRepository(
        private val delegate: CartRepository
    ) : CartRepository by delegate {

        var beforeNextSave: (suspend () -> Unit)? = null

        override suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError> {
            val action = beforeNextSave
            beforeNextSave = null
            action?.invoke()
            return delegate.save(event)
        }
    }

    // The shopper's, version 2, holding 2 of productA and 3 of productB, with 5 of each in stock
    private suspend fun saveCart() {
        cartRepository.save(Cart.create(cartId, shopperId, time)).unwrap()
        shopperRepository.save(Shopper.create(shopperId, cartId, time, signedIn = false)).unwrap()
        cartRepository.save(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 1,
                createdAt = time,
                productId = productA,
                productVersion = 0,
                quantity = 2
            )
        ).unwrap()
        cartRepository.save(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 2,
                createdAt = time,
                productId = productB,
                productVersion = 0,
                quantity = 3
            )
        ).unwrap()
        saveProduct(productA, "Product A", 5)
        saveProduct(productB, "Product B", 5)
    }

    private suspend fun saveProduct(id: ProductId, name: String, stock: Int) {
        productRepository.saveNew(id, name)
        inventory.receive(id, stock, time).unwrap()
    }

    /** Lets inventory catch up with what sales has published first, as it soon would */
    private suspend fun assertStock(productId: ProductId, onHand: Int, reserved: Int) {
        inventoryReactions.runUntilSettled()
        val item = assertNotNull(items.findItem(productId))
        assertEquals(onHand, item.onHand)
        assertEquals(reserved, item.reserved)
    }

    // Holding and freeing the cart change its version, so this checks what it holds
    private suspend fun assertCartUntouched() {
        val cart = assertNotNull(cartRepository.findCart(cartId))
        assertEquals(2, cart.findItemByProductId(productA)?.quantity)
        assertEquals(3, cart.findItemByProductId(productB)?.quantity)
        assertEquals(2, cart.size())
    }

    private suspend fun status(id: CheckoutId) = checkoutRepository.findById(id)?.status

    @Test
    fun `start that loses a race returns the winner's prices`() = runBlocking {
        saveCart()
        val racingService = serviceRacing(winnerRecorded = true)

        assertEquals(Money.usd(1400).unwrap(), racingService.start(shopperId).unwrap().checkout.total)
    }

    @Test
    fun `start that loses a race before the winner records its checkout asks to try again`() = runBlocking {
        saveCart()
        val racingService = serviceRacing(winnerRecorded = false)

        assertEquals(CheckoutStarting(cartId), racingService.start(shopperId).getError())
        assertStock(productA, 5, 2)
    }

    /** A reservation for the cart, as if a start reserved its stock and then stopped before recording its checkout */
    private suspend fun strandedReservation(): Reservation =
        inventory.reserve(
            ReservationRequest(
                id = ReservationId.random(),
                holder = cartId.toString(),
                lines = listOf(ReservationLine(productA, 2)),
                expiresAt = time + holdDuration
            ),
            time
        ).unwrap()

    @Test
    fun `a start that stopped before recording its checkout is replaced on the next start`() = runBlocking {
        saveCart()
        val stranded = strandedReservation()
        time += 2.minutes

        val checkout = service.start(shopperId).unwrap().checkout

        assertEquals(CheckoutStatus.Active, checkout.status)
        assertEquals(ReservationStatus.Released(ReleaseReason.REQUESTED), inventory.findReservation(stranded.id)?.status)
        // Only the new checkout holds the cart's stock
        assertStock(productA, 5, 2)
    }

    @Test
    fun `a reservation without a checkout is left while its start may still be recording it`() = runBlocking {
        saveCart()
        val reserving = strandedReservation()
        time += 10.seconds

        assertEquals(CheckoutStarting(cartId), service.start(shopperId).getError())
        assertEquals(ReservationStatus.Active, inventory.findReservation(reserving.id)?.status)
    }

    /** A checkout for the cart, as if a start recorded it and then stopped before holding the cart */
    private suspend fun strandedCheckout(): CheckoutId {
        cartRepository.beforeNextSave = { throw IllegalStateException("The request stopped") }
        val _ = assertFailsWith<IllegalStateException> { service.start(shopperId) }
        val checkout = assertNotNull(checkoutRepository.findOpen(cartId))
        assertNull(cartRepository.findCart(cartId)?.checkoutId)
        return checkout.id
    }

    @Test
    fun `a checkout left without holding its cart holds it on the next start`() = runBlocking {
        saveCart()
        val stranded = strandedCheckout()
        time += 2.minutes

        assertEquals(stranded, service.start(shopperId).unwrap().checkout.id)
        assertEquals(stranded, cartRepository.findCart(cartId)?.checkoutId)
        assertStock(productA, 5, 2)
    }

    @Test
    fun `a checkout left without holding its cart ends if the cart changed and the next start replaces it`() = runBlocking {
        saveCart()
        val stranded = strandedCheckout()
        val cart = assertNotNull(cartRepository.findCart(cartId))
        cartRepository.save(cart.updateQuantity(productA, 1, time).unwrap()).unwrap()
        time += 2.minutes

        val checkout = service.start(shopperId).unwrap().checkout

        assertNotEquals(stranded, checkout.id)
        assertEquals(listOf(CheckoutLine(productA, 1, Money.usd(1000).unwrap()), CheckoutLine(productB, 3, Money.usd(1000).unwrap())), checkout.lines)
        assertEquals(CheckoutStatus.Ended(EndReason.CART_CHANGED), status(stranded))
        assertEquals(checkout.id, cartRepository.findCart(cartId)?.checkoutId)
        // Only the new checkout holds the cart's stock
        assertStock(productA, 5, 1)
    }

    @Test
    fun `a checkout left without holding its cart can't be paid for once the cart changed`() = runBlocking {
        saveCart()
        val stranded = strandedCheckout()
        val cart = assertNotNull(cartRepository.findCart(cartId))
        cartRepository.save(cart.updateQuantity(productA, 1, time).unwrap()).unwrap()
        time += 2.minutes

        assertEquals(
            CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.CART_CHANGED))),
            service.complete(shopperId, stranded, succeedingCard).getError()
        )
        assertEquals(emptyList(), orderRepository.findPage(after = null, Page.SIZE).items)
        assertStock(productA, 5, 0)
    }

    @Test
    fun `a checkout without its cart isn't paid for while its start may still be holding it`() = runBlocking {
        saveCart()
        val stranded = strandedCheckout()
        time += 10.seconds

        assertEquals(CheckoutStarting(cartId), service.complete(shopperId, stranded, succeedingCard).getError())
        assertEquals(CheckoutStatus.Active, status(stranded))
    }

    /**
     * The service, as if another request reserved stock for the cart just before it, at $7.00 for
     * 2 of productA, and had recorded its checkout if [winnerRecorded]
     */
    private fun serviceRacing(winnerRecorded: Boolean): CheckoutService {
        val winner = ReservationRequest(
            id = ReservationId.random(),
            holder = cartId.toString(),
            lines = listOf(ReservationLine(productA, 2)),
            expiresAt = startedAt + holdDuration
        )
        // Just before this request's reservation is saved, the winner's is
        val racing = object : ReservationRepository by reservations {
            private var raced = false

            override suspend fun save(event: ReservationEvent): Result<Unit, ReservationRepositoryError> {
                if (raced || event !is ReservationRequested) {
                    return reservations.save(event)
                }
                raced = true
                val at = event.createdAt
                val _ = inventory.reserve(winner, at).unwrap()
                if (winnerRecorded) {
                    checkoutRepository.save(
                        Checkout.create(
                            CheckoutId.random(),
                            cartId,
                            cartVersion = 2,
                            reservationId = winner.id,
                            lines = listOf(CheckoutLine(productA, 2, Money.usd(700).unwrap())),
                            expiresAt = winner.expiresAt,
                            at
                        )
                    ).unwrap()
                }
                return reservations.save(event)
            }
        }
        return CheckoutService(
            cartRepository,
            shopperRepository,
            productRepository,
            inventory = Inventory(items, racing, StreamsRestockRepository(aggregates)) { time },
            checkoutRepository,
            orderRepository,
            paymentProcessor,
            holdDuration,
            serviceLog = serviceLog
        ) { time }
    }

    @Test
    fun `complete buys the items and empties the cart`() = runBlocking {
        saveCart()
        val checkout = service.start(shopperId).unwrap().checkout

        val completed = service.complete(shopperId, checkout.id, succeedingCard).unwrap().checkout

        assertEquals(CheckoutStatus.Completed, completed.status)
        assertEquals(ReservationStatus.Pinned, inventory.findReservation(checkout.reservationId)?.status)
        inventoryReactions.runUntilSettled()
        assertEquals(ReservationStatus.Committed, inventory.findReservation(checkout.reservationId)?.status)
        assertStock(productA, 3, 0)
        assertStock(productB, 2, 0)

        val cart = assertNotNull(cartRepository.findCart(cartId))
        assertEquals(4, cart.version)
        assertEquals(0, cart.size())
        assertNull(cart.checkoutId)
        assertEquals(
            listOf<CartEvent>(
                CartCheckoutStarted(
                    id = cartId,
                    sequenceNumber = 3,
                    createdAt = startedAt,
                    checkoutId = checkout.id
                ),
                CartCheckedOut(
                    id = cartId,
                    sequenceNumber = 4,
                    createdAt = startedAt,
                    checkoutId = checkout.id
                )
            ),
            cartRepository.findEvents(cartId, 3)
        )
        assertNull(service.findActive(shopperId).unwrap())
    }

    @Test
    fun `cart can check out again after completing`() = runBlocking {
        saveCart()
        val _ = service.complete(shopperId, service.start(shopperId).unwrap().checkout.id, succeedingCard).unwrap().checkout
        cartRepository.save(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 5,
                createdAt = time,
                productId = productA,
                productVersion = 0,
                quantity = 1
            )
        ).unwrap()

        val second = service.complete(shopperId, service.start(shopperId).unwrap().checkout.id, succeedingCard).unwrap().checkout

        assertEquals(5, second.cartVersion)
        assertStock(productA, 2, 0)
        assertEquals(0, cartRepository.findCart(cartId)?.size())
    }

    /** Changes the cart as another request would, with its own clock */
    private fun cartService(checkouts: CheckoutRepository = checkoutRepository, at: Instant) =
        CartService(cartRepository, shopperRepository, productRepository, StreamsProductFamilyRepository(aggregates), StreamsAttributeRepository(aggregates), productSearch, inventory, checkouts, serviceLog) { at }

    @Test
    fun `complete fails after a cart change let go of the expired checkout`() = runBlocking {
        saveCart()
        val checkout = service.start(shopperId).unwrap().checkout
        val _ = cartService(at = checkout.expiresAt).changeItemQuantity(shopperId, productA, 1).unwrap()

        // As if completing read the clock just before expiry, then waited for the lock
        time = checkout.expiresAt - 1.milliseconds

        assertEquals(
            CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.EXPIRED))),
            service.complete(shopperId, checkout.id, succeedingCard).getError()
        )
        assertEquals(emptyList(), paymentEvents())
        assertEquals(emptyList(), orderRepository.findPage(after = null, Page.SIZE).items)
        assertStock(productA, 5, 0)
        assertStock(productB, 5, 0)
    }

    /** Runs an action just before the next save, as if another request changed the checkout first */
    private class InterleavingCheckoutRepository(
        private val delegate: CheckoutRepository
    ) : CheckoutRepository by delegate {

        var beforeNextSave: (suspend () -> Unit)? = null

        override suspend fun save(event: CheckoutEvent): Result<Unit, CheckoutRepositoryError> {
            val action = beforeNextSave
            beforeNextSave = null
            action?.invoke()
            return delegate.save(event)
        }
    }

    @Test
    fun `a cart change keeps the hold if completing began first`() = runBlocking {
        saveCart()
        val checkout = service.start(shopperId).unwrap().checkout
        // As if paying began just before the expiry was recorded, having read the clock before expiry
        val checkouts = InterleavingCheckoutRepository(checkoutRepository)
        checkouts.beforeNextSave = {
            val latest = assertNotNull(checkoutRepository.findById(checkout.id))
            checkoutRepository.save(latest.beginCompletion(checkout.expiresAt - 1.milliseconds).unwrap()).unwrap()
        }

        assertEquals(
            CartServiceError.CartRefused(io.dfox.commerce.domain.sales.cart.CheckoutInProgress(checkout.id)),
            cartService(checkouts, checkout.expiresAt).changeItemQuantity(shopperId, productA, 1).getError()
        )
        assertEquals(checkout.id, cartRepository.findCart(cartId)?.checkoutId)
        assertCartUntouched()
        assertEquals(CheckoutStatus.Completing, status(checkout.id))
    }

    @Test
    fun `complete goes ahead if another request began and abandoned paying after it read the checkout`() = runBlocking {
        saveCart()
        val checkout = service.start(shopperId).unwrap().checkout
        val checkouts = InterleavingCheckoutRepository(checkoutRepository)
        // As if another request began paying and its payment was refused, just before this one saves
        checkouts.beforeNextSave = {
            val latest = assertNotNull(checkoutRepository.findById(checkout.id))
            val began = latest.beginCompletion(time).unwrap()
            checkoutRepository.save(began).unwrap()
            checkoutRepository.save(assertNotNull(latest.applyEvent(began).completing).abandon(time)).unwrap()
        }
        val service = CheckoutService(
            cartRepository,
            shopperRepository,
            productRepository,
            inventory,
            checkouts,
            orderRepository,
            paymentProcessor,
            holdDuration,
            serviceLog = serviceLog
        ) { time }

        assertEquals(CheckoutStatus.Completed, service.complete(shopperId, checkout.id, succeedingCard).unwrap().checkout.status)
    }

    @Test
    fun `checkout cannot be completed cancelled or expired while completing`() = runBlocking {
        saveCart()
        val checkout = service.start(shopperId).unwrap().checkout
        val inProgress = CheckoutRefused(CheckoutCompleting(checkout.id))
        cartRepository.beforeNextSave = {
            assertEquals(inProgress, service.complete(shopperId, checkout.id, succeedingCard).getError())
            assertEquals(inProgress, service.cancel(shopperId, checkout.id).getError())
            assertEquals(0, inventory.expireReservations(afterExpiry))
            assertEquals(checkout.id, service.start(shopperId).unwrap().checkout.id)
        }

        assertEquals(CheckoutStatus.Completed, service.complete(shopperId, checkout.id, succeedingCard).unwrap().checkout.status)
        assertStock(productA, 3, 0)
    }

    @Test
    fun `complete finishes even if the caller is cancelled`() = runBlocking {
        saveCart()
        val checkout = service.start(shopperId).unwrap().checkout
        lateinit var caller: Job
        cartRepository.beforeNextSave = {
            caller.cancel()

            // Suspends, as a slow save would, so the cancellation lands while the save is under way
            yield()
        }

        caller = launch(start = CoroutineStart.LAZY) {
            val _ = service.complete(shopperId, checkout.id, succeedingCard)
        }
        caller.join()

        assertEquals(true, caller.isCancelled)
        assertEquals(CheckoutStatus.Completed, status(checkout.id))
        assertStock(productA, 3, 0)
        assertEquals(0, cartRepository.findCart(cartId)?.size())
    }

    /** What the processor did, leaving out each call it refused */
    private suspend fun paymentEvents() = webhooks.sent().filterNot { it is PaymentFailed }

    @Test
    fun `completing again takes no more money`() = runBlocking {
        saveCart()
        val checkout = service.start(shopperId).unwrap().checkout

        val _ = service.complete(shopperId, checkout.id, succeedingCard).unwrap().checkout
        val _ = service.complete(shopperId, checkout.id, succeedingCard).unwrap().checkout

        assertEquals(1, paymentEvents().count { it is PaymentCaptured })
    }

    /**
     * A checkout whose request began paying, pinned its stock, took the money if [paid], and then
     * stopped. If [pinnedProducts] is false, it stopped after recording the pin on the reservation
     * but before any product was pinned.
     */
    private suspend fun stoppedWhilePaying(paid: Boolean, pinnedProducts: Boolean = true): Checkout {
        saveCart()
        val checkout = assertNotNull(checkoutRepository.findById(service.start(shopperId).unwrap().checkout.id))
        val began = checkout.beginCompletion(time).unwrap()
        checkoutRepository.save(began).unwrap()
        if (pinnedProducts) {
            val _ = inventory.pin(checkout.reservationId, time).unwrap()
        }
        else {
            val reservation = assertNotNull(reservations.findReservation(checkout.reservationId))
            reservations.save(reservation.pin(time).unwrap()).unwrap()
        }
        if (paid) {
            val authorization = paymentProcessor.authorize(
                checkout.total,
                succeedingCard,
                reference = checkout.id.toString(),
                idempotencyKey = "stopped:authorize"
            ).unwrap()
            val _ = paymentProcessor.capture(authorization.id, "stopped:capture").unwrap()
        }
        return checkout.applyEvent(began)
    }

    @Test
    fun `recovery finishes a sale whose request stopped after taking the money`() = runBlocking {
        val checkout = stoppedWhilePaying(paid = true)
        time += 6.minutes

        assertEquals(listOf<ServiceEvent>(CompletionsRecovered(time, completed = 1, abandoned = 0)), service.recoverCompletions())

        assertEquals(CheckoutStatus.Completed, status(checkout.id))
        assertEquals(checkout.id.value, orderRepository.findPage(after = null, Page.SIZE).items.single().id.value)
        assertEquals(null, cartRepository.findCart(cartId)?.checkoutId)
        assertStock(productA, 3, 0)
        assertStock(productB, 2, 0)
    }

    /** The webhook the processor sent when it took the checkout's money, which is the only capture in these tests */
    private suspend fun captured() = paymentEvents().filterIsInstance<PaymentCaptured>().single()

    private suspend fun orders() = orderRepository.findPage(after = null, Page.SIZE).items

    // Published as each checkout is saved
    private suspend fun paidCheckouts(): List<CheckoutPaid> = salesLog.events().filterIsInstance<CheckoutPaid>()

    @Test
    fun `the capture webhook finishes a sale whose request stopped after taking the money without waiting for recovery`() = runBlocking {
        val checkout = stoppedWhilePaying(paid = true)

        // No time has passed, so recovery would leave it alone
        assertEquals(Ok(Unit), service.handle(captured()))

        assertEquals(CheckoutStatus.Completed, status(checkout.id))
        assertEquals(listOf(checkout.id.value), orders().map { it.id.value })
        assertEquals(null, cartRepository.findCart(cartId)?.checkoutId)
        assertStock(productA, 3, 0)
        assertStock(productB, 2, 0)
    }

    @Test
    fun `the request and the webhook finishing a sale at once record it once`() = runBlocking {
        saveCart()
        val checkout = service.start(shopperId).unwrap().checkout
        // The webhook is handled just as the request, having paid, is about to check out the cart
        cartRepository.beforeNextSave = { service.handle(captured()).unwrap() }

        val completed = service.complete(shopperId, checkout.id, succeedingCard).unwrap()

        assertEquals(CheckoutStatus.Completed, completed.checkout.status)
        assertEquals(1, orders().size)
        assertEquals(1, paidCheckouts().size)
        assertEquals(null, cartRepository.findCart(cartId)?.checkoutId)
        assertStock(productA, 3, 0)
    }

    @Test
    fun `recovery finishes pinning stock that stopped part way before selling it`() = runBlocking {
        val checkout = stoppedWhilePaying(paid = true, pinnedProducts = false)
        time += 6.minutes

        val _ = service.recoverCompletions()

        assertEquals(CheckoutStatus.Completed, status(checkout.id))
        assertStock(productA, 3, 0)
    }

    @Test
    fun `recovery reopens a checkout whose request stopped before paying`() = runBlocking {
        val checkout = stoppedWhilePaying(paid = false)
        time += 6.minutes

        assertEquals(listOf<ServiceEvent>(CompletionsRecovered(time, completed = 0, abandoned = 1)), service.recoverCompletions())

        assertEquals(CheckoutStatus.Active, status(checkout.id))
        assertEquals(ReservationStatus.Active, inventory.findReservation(checkout.reservationId)?.status)
        assertEquals(emptyList(), orderRepository.findPage(after = null, Page.SIZE).items)
        // It can be paid for as usual, before it expires
        assertEquals(CheckoutStatus.Completed, service.complete(shopperId, checkout.id, succeedingCard).unwrap().checkout.status)
    }

}
