package io.dfox.commerce.service.sales.checkout

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.newProduct
import io.dfox.commerce.domain.catalog.product.withPrice
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationClosed
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.StockShortage
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.payments.Authorization
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartNotFound
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.checkout.CheckoutClosed
import io.dfox.commerce.domain.sales.checkout.CheckoutCursor
import io.dfox.commerce.domain.sales.checkout.CheckoutCompleting
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutNotFound
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.checkout.CheckoutVersionConflict
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.domain.sales.order.OrderPlaced
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CartEmpty
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CartRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutExpiryFailed
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CompletionRecoveryFailed
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.InsufficientStock
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.PaidCheckoutNotCompleting
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.PaymentRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.ProductsNotFound
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import io.dfox.commerce.domain.inventory.InsufficientStock as RepositoryInsufficientStock

/**
 * What one request does with what each port tells it. Races between requests, and finishing what
 * a request that stopped part way left, depend on the real repositories, inventory and processor,
 * so they're tested in commerce-app's integrated suite, as CheckoutProcessTest.
 */
class CheckoutServiceTest {

    private val startedAt = Instant.parse("2026-01-01T12:00:00Z")
    private val holdDuration = 10.minutes
    private val afterExpiry = startedAt + holdDuration + 1.minutes
    private var time = startedAt

    private val cartRepository = mockk<CartRepository>()
    private val productRepository = mockk<ProductRepository>()
    private val inventory = mockk<Inventory>()
    private val checkoutRepository = mockk<CheckoutRepository>()
    private val orderRepository = mockk<OrderRepository>()
    private val paymentProcessor = mockk<PaymentProcessor>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val service = CheckoutService(
        cartRepository,
        productRepository,
        inventory,
        checkoutRepository,
        orderRepository,
        paymentProcessor,
        holdDuration,
        serviceLog = serviceLog
    ) { time }

    private val productA = newProduct(ProductId.random(), "Product A")
    private val productB = newProduct(ProductId.random(), "Product B")
    private val cartId = CartId.random()
    private val checkoutId = CheckoutId.random()
    private val reservationId = ReservationId.random()
    private val card = PaymentMethod("pm_card_visa")

    // Version 2, holding 2 of productA and 3 of productB, both at $10.00
    private val cart = Cart.applyCreate(cartId, startedAt)
        .let { cart -> cart.applyEvent(cart.addItem(productA.id, 0, 2, startedAt).unwrap()) }
        .let { cart -> cart.applyEvent(cart.addItem(productB.id, 0, 3, startedAt).unwrap()) }

    // The cart, held by the checkout
    private val held = cart.applyEvent(cart.startCheckout(checkoutId, startedAt).unwrap())

    // The checkout that starting makes, for $50.00, and the reservation it holds the stock with
    private val startedEvent = Checkout.create(
        checkoutId,
        cartId = cartId,
        cartVersion = 2,
        reservationId = reservationId,
        lines = listOf(CheckoutLine(productA.id, 2, usd(1000)), CheckoutLine(productB.id, 3, usd(1000))),
        expiresAt = startedAt + holdDuration,
        at = startedAt
    )
    private val started = Checkout.applyStarted(startedEvent)
    private val request = ReservationRequest(
        reservationId,
        holder = cartId.toString(),
        lines = listOf(ReservationLine(productA.id, 2), ReservationLine(productB.id, 3)),
        expiresAt = startedAt + holdDuration
    )
    private val reservation = reservationFor(request)
    private val pinned = reservation.applyEvent(reservation.pin(startedAt).unwrap())

    // The checkout once paying for it began
    private val completing = started.applyEvent(started.beginCompletion(startedAt).unwrap())

    init {
        coEvery { cartRepository.findCart(any()) } returns null
        coEvery { cartRepository.findCart(cartId) } returns cart
        coEvery { cartRepository.save(any()) } returns Ok(Unit)
        catalogHas(productA, productB)
        every { inventory.newReservationId(cartId.toString()) } returns reservationId
        coEvery { inventory.reserve(any(), any()) } answers { Ok(reservationFor(firstArg())) }
        coEvery { inventory.release(any(), any()) } returns Ok(reservation)
        coEvery { inventory.pin(reservationId, any()) } returns Ok(pinned)
        coEvery { inventory.unpin(reservationId) } returns Ok(reservation)
        coEvery { inventory.finishStep(reservationId, any()) } returns Ok(pinned)
        coEvery { inventory.findReservation(reservationId) } returns pinned
        every { checkoutRepository.newId(cartId) } returns checkoutId
        coEvery { checkoutRepository.findOpen(cartId) } returns null
        coEvery { checkoutRepository.findById(any()) } returns null
        coEvery { checkoutRepository.save(any()) } returns Ok(Unit)
        coEvery { orderRepository.findById(any()) } returns null
        coEvery { orderRepository.save(any()) } returns Ok(Unit)
        coEvery { paymentProcessor.authorize(any(), any(), any(), any()) } returns
            Ok(Authorization("auth-1", usd(5000), checkoutId.toString()))
        coEvery { paymentProcessor.capture("auth-1", "auth-1:capture") } returns Ok(Capture("capture-1", "auth-1", usd(5000)))
        coEvery { paymentProcessor.findCapture(checkoutId.toString()) } returns Ok(null)
        coEvery { paymentProcessor.findAuthorizations(checkoutId.toString()) } returns Ok(emptyList())
        coEvery { paymentProcessor.void(any(), any()) } returns Ok(Unit)
    }

    private fun usd(cents: Long) = Money.usd(cents).unwrap()

    /** What inventory holds for [request], once it's held every product */
    private fun reservationFor(request: ReservationRequest): Reservation {
        val requested = Reservation.applyRequested(Reservation.request(request, startedAt))
        return requested.applyEvent(requested.held(startedAt).unwrap())
    }

    /** The catalog has [products], each at its latest version */
    private fun catalogHas(vararg products: Product) {
        val latest = products.associateBy { it.id }
        coEvery { productRepository.findByIds(any()) } answers {
            firstArg<Set<ProductId>>().mapNotNull { id -> latest[id] }.associateBy { it.id }
        }
    }

    /** [checkout] as the checkout repository has it, holding the cart unless it has let it go */
    private fun stored(checkout: Checkout): Checkout {
        coEvery { checkoutRepository.findById(checkout.id) } returns checkout
        val open = checkout.status == CheckoutStatus.Active || checkout.status == CheckoutStatus.Completing
        coEvery { checkoutRepository.findOpen(cartId) } returns checkout.takeIf { open }
        coEvery { cartRepository.findCart(cartId) } returns if (open) held else cart
        return checkout
    }

    private fun Checkout.cancelled(): Checkout = applyEvent(cancel(startedAt).unwrap())

    private fun Checkout.completed(): Checkout = applyEvent(checkNotNull(completing).complete(startedAt))

    @Test
    fun testStartReservesEverythingInTheCartAndRecordsTheCheckoutAtTodaysPrices() = runBlocking {
        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(started, checkout)
        coVerifyCalled { inventory.reserve(request, startedAt) }
        coVerifyCalled { checkoutRepository.save(startedEvent) }
    }

    @Test
    fun testStartHoldsTheCartSoThatItCannotChange() = runBlocking {
        val _ = service.start(cartId).unwrap()

        coVerifyCalled { cartRepository.save(cart.startCheckout(checkoutId, startedAt).unwrap()) }
    }

    @Test
    fun testStartFixesTheCurrentPrices() = runBlocking {
        catalogHas(productA.withPrice(1500), productB)

        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(listOf(usd(1500), usd(1000)), checkout.lines.map { it.unitPrice })
        assertEquals(usd(6000), checkout.total)
    }

    @Test
    fun testStartReturnsTheActiveCheckout() = runBlocking {
        val _ = stored(started)

        assertEquals(started, service.start(cartId).unwrap().checkout)
        coVerifyCalled(times = 0) { inventory.reserve(any(), any()) }
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun testStartReportsUnknownCart() = runBlocking {
        coEvery { cartRepository.findCart(cartId) } returns null

        assertEquals(CartRefused(CartNotFound(cartId)), service.start(cartId).getError())
        coVerifyCalled { serviceLog.recordError(CartRefused(CartNotFound(cartId))) }
    }

    @Test
    fun testStartReportsEmptyCart() = runBlocking {
        coEvery { cartRepository.findCart(cartId) } returns Cart.applyCreate(cartId, startedAt)

        assertEquals(CartEmpty(cartId), service.start(cartId).getError())
    }

    @Test
    fun testStartReportsEveryMissingProductWithoutReserving() = runBlocking {
        catalogHas()

        assertEquals(ProductsNotFound(cartId, setOf(productA.id, productB.id)), service.start(cartId).getError())
        coVerifyCalled(times = 0) { inventory.reserve(any(), any()) }
    }

    @Test
    fun testStartReportsOnlyTheProductsThatAreMissing() = runBlocking {
        catalogHas(productA)

        assertEquals(ProductsNotFound(cartId, setOf(productB.id)), service.start(cartId).getError())
    }

    @Test
    fun testStartNamesShortItemsFromTheProductsItAlreadyFound() = runBlocking {
        coEvery { inventory.reserve(any(), any()) } returns
            Err(RepositoryInsufficientStock(listOf(StockShortage(productA.id, requested = 2, available = 1))))

        assertEquals(
            InsufficientStock(listOf(ProductShortage(productA.id, productA.translations, requested = 2, available = 1))),
            service.start(cartId).getError()
        )
        coVerifyCalled(times = 1) { productRepository.findByIds(any()) }
        coVerifyCalled(times = 0) { checkoutRepository.save(any()) }
    }

    @Test
    fun testStartAfterExpiryEndsTheExpiredCheckoutAndStartsANewOne() = runBlocking {
        val _ = stored(started)
        val next = CheckoutId.random()
        every { checkoutRepository.newId(cartId) } returns next
        time = afterExpiry

        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(next, checkout.id)
        assertEquals(afterExpiry + holdDuration, checkout.expiresAt)
        coVerifyCalled { checkoutRepository.save(started.expire(afterExpiry).unwrap()) }
        coVerifyCalled { inventory.release(reservationId, afterExpiry) }
        coVerifyCalled { cartRepository.save(checkNotNull(held.heldBy(checkoutId)).endCheckout(afterExpiry)) }
    }

    @Test
    fun testStartEndsItsCheckoutAndReleasesTheStockWhenTheCartChangesBeforeItIsHeld() = runBlocking {
        val conflict = CartVersionConflict(cartId, 3, 3)
        coEvery { cartRepository.save(any()) } returns Err(conflict)

        assertEquals(CartRefused(conflict), service.start(cartId).getError())
        coVerifyCalled { checkoutRepository.save(started.endForCartChange(startedAt).unwrap()) }
        coVerifyCalled { inventory.release(reservationId, startedAt) }
    }

    @Test
    fun testFindActiveIsNullForACartWithoutACheckout() = runBlocking {
        assertNull(service.findActive(cartId).unwrap())
    }

    @Test
    fun testFindActiveFindsTheCartsCheckoutUntilItExpires() = runBlocking {
        val _ = stored(started)

        assertEquals(started, service.findActive(cartId).unwrap()?.checkout)

        time = afterExpiry
        assertNull(service.findActive(cartId).unwrap())
    }

    @Test
    fun testFindActiveRefusesAnUnknownCart() = runBlocking {
        val unknown = CartId.random()

        assertEquals(CartRefused(CartNotFound(unknown)), service.findActive(unknown).getError())
    }

    @Test
    fun testCompleteTakesTheTotalThenRecordsTheSale() = runBlocking {
        val _ = stored(started)

        val checkout = service.complete(checkoutId, card).unwrap().checkout

        assertEquals(CheckoutStatus.Completed, checkout.status)
        coVerifyCalled { checkoutRepository.save(started.beginCompletion(startedAt).unwrap()) }
        coVerifyCalled { inventory.pin(reservationId, startedAt) }
        coVerifyCalled { paymentProcessor.authorize(usd(5000), card, checkoutId.toString(), any()) }
        coVerifyCalled { paymentProcessor.capture("auth-1", "auth-1:capture") }
        coVerifyCalled { cartRepository.save(checkNotNull(held.heldBy(checkoutId)).checkOut(startedAt)) }
        coVerifyCalled { orderRepository.save(any()) }
        coVerifyCalled { checkoutRepository.save(checkNotNull(completing.completing).complete(startedAt)) }
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun testTheOrderKeepsTheProductDetailsAtTheCheckoutsFixedPrices() = runBlocking {
        val _ = stored(started)
        catalogHas(productA.withPrice(9999), productB)
        val placed = slot<OrderPlaced>()
        coEvery { orderRepository.save(capture(placed)) } returns Ok(Unit)

        val _ = service.complete(checkoutId, card).unwrap()

        assertEquals(checkoutId.value, placed.captured.orderId.value)
        assertEquals("capture-1", placed.captured.captureId)
        val line = placed.captured.lines.single { it.productId == productA.id }
        assertEquals(productA.sku, line.sku)
        assertEquals(productA.translations, line.translations)
        assertEquals(usd(1000), line.unitPrice)
    }

    @Test
    fun testCompleteAgainReturnsTheCompletedCheckoutWithoutPaying() = runBlocking {
        val completed = stored(completing.completed())

        assertEquals(completed, service.complete(checkoutId, card).unwrap().checkout)
        coVerifyCalled(times = 0) { paymentProcessor.authorize(any(), any(), any(), any()) }
    }

    @Test
    fun testCompleteReportsUnknownCheckout() = runBlocking {
        val unknown = CheckoutId.random()

        assertEquals(CheckoutRefused(CheckoutNotFound(unknown)), service.complete(unknown, card).getError())
    }

    @Test
    fun testCompleteAfterExpiryFailsAndReturnsTheStock() = runBlocking {
        val _ = stored(started)
        time = afterExpiry

        assertEquals(CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.EXPIRED))), service.complete(checkoutId, card).getError())
        coVerifyCalled { inventory.release(reservationId, afterExpiry) }
        coVerifyCalled(times = 0) { paymentProcessor.authorize(any(), any(), any(), any()) }
    }

    @Test
    fun testCompleteAfterCancelFails() = runBlocking {
        val _ = stored(started.cancelled())

        assertEquals(CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.CANCELLED))), service.complete(checkoutId, card).getError())
    }

    @Test
    fun testStockThatRanOutAsPayingBeganEndsTheAttemptAsExpired() = runBlocking {
        val _ = stored(started)
        coEvery { inventory.pin(reservationId, any()) } returns Err(ReservationClosed(ReservationStatus.Released(ReleaseReason.EXPIRED)))

        assertEquals(CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.EXPIRED))), service.complete(checkoutId, card).getError())
        coVerifyCalled { checkoutRepository.save(checkNotNull(completing.completing).abandon(startedAt)) }
        coVerifyCalled(times = 0) { paymentProcessor.authorize(any(), any(), any(), any()) }
    }

    @Test
    fun testCompleteReportsEveryMissingProductWithoutTakingMoney() = runBlocking {
        val _ = stored(started)
        catalogHas()

        assertEquals(ProductsNotFound(cartId, setOf(productA.id, productB.id)), service.complete(checkoutId, card).getError())
        coVerifyCalled { inventory.unpin(reservationId) }
        coVerifyCalled { checkoutRepository.save(checkNotNull(completing.completing).abandon(startedAt)) }
        coVerifyCalled(times = 0) { paymentProcessor.authorize(any(), any(), any(), any()) }
    }

    @Test
    fun testADeclinedCardLeavesTheCheckoutActiveForAnotherCard() = runBlocking {
        val _ = stored(started)
        val declined = PaymentDeclined(DeclineReason.INSUFFICIENT_FUNDS)
        coEvery { paymentProcessor.authorize(any(), any(), any(), any()) } returns Err(declined)

        assertEquals(PaymentRefused(declined), service.complete(checkoutId, card).getError())
        coVerifyCalled { inventory.unpin(reservationId) }
        coVerifyCalled { checkoutRepository.save(checkNotNull(completing.completing).abandon(startedAt)) }
        coVerifyCalled(times = 0) { orderRepository.save(any()) }
        coVerifyCalled { serviceLog.recordError(PaymentRefused(declined)) }
    }

    @Test
    fun testAnUnavailableProcessorLeavesTheCheckoutActive() = runBlocking {
        val _ = stored(started)
        coEvery { paymentProcessor.authorize(any(), any(), any(), any()) } returns Err(PaymentUnavailable)

        assertEquals(PaymentRefused(PaymentUnavailable), service.complete(checkoutId, card).getError())
        coVerifyCalled { checkoutRepository.save(checkNotNull(completing.completing).abandon(startedAt)) }
    }

    @Test
    fun testAnAuthorizationWhoseAnswerWasLostIsVoided() = runBlocking {
        val _ = stored(started)
        coEvery { paymentProcessor.authorize(any(), any(), any(), any()) } returns Err(PaymentUnavailable)
        coEvery { paymentProcessor.findAuthorizations(checkoutId.toString()) } returns
            Ok(listOf(Authorization("auth-1", usd(5000), checkoutId.toString())))

        assertEquals(PaymentRefused(PaymentUnavailable), service.complete(checkoutId, card).getError())
        coVerifyCalled { paymentProcessor.void("auth-1", "auth-1:void") }
    }

    @Test
    fun testACaptureThatFailsVoidsTheHoldAndLeavesTheCheckoutActive() = runBlocking {
        val _ = stored(started)
        coEvery { paymentProcessor.capture(any(), any()) } returns Err(PaymentUnavailable)
        coEvery { paymentProcessor.findAuthorizations(checkoutId.toString()) } returns
            Ok(listOf(Authorization("auth-1", usd(5000), checkoutId.toString())))

        assertEquals(PaymentRefused(PaymentUnavailable), service.complete(checkoutId, card).getError())
        coVerifyCalled { paymentProcessor.void("auth-1", "auth-1:void") }
        coVerifyCalled { checkoutRepository.save(checkNotNull(completing.completing).abandon(startedAt)) }
    }

    @Test
    fun testACaptureWhoseAnswerWasLostStillCompletesTheSale() = runBlocking {
        val _ = stored(started)
        coEvery { checkoutRepository.findById(checkoutId) } returnsMany listOf(started, completing.completed())
        coEvery { paymentProcessor.capture(any(), any()) } returns Err(PaymentUnavailable)
        coEvery { paymentProcessor.findCapture(checkoutId.toString()) } returns Ok(Capture("capture-1", "auth-1", usd(5000)))

        assertEquals(CheckoutStatus.Completed, service.complete(checkoutId, card).unwrap().checkout.status)
        coVerifyCalled { orderRepository.save(any()) }
        coVerifyCalled(times = 0) { paymentProcessor.void(any(), any()) }
    }

    @Test
    fun testAFailedPaymentTheProcessorCantExplainStaysCompletingUntilRecoverySettlesIt() = runBlocking {
        val _ = stored(started)
        coEvery { paymentProcessor.capture(any(), any()) } returns Err(PaymentUnavailable)
        coEvery { paymentProcessor.findCapture(checkoutId.toString()) } returns Err(PaymentUnavailable)

        assertEquals(PaymentRefused(PaymentUnavailable), service.complete(checkoutId, card).getError())
        // Its hold may still be on the card, so it isn't let go until the processor can say
        coVerifyCalled(times = 0) { inventory.unpin(any()) }
        coVerifyCalled(times = 0) { checkoutRepository.save(checkNotNull(completing.completing).abandon(startedAt)) }
    }

    @Test
    fun testCancelEndsTheCheckoutAndLetsTheStockAndTheCartGo() = runBlocking {
        val _ = stored(started)

        assertEquals(CheckoutStatus.Ended(EndReason.CANCELLED), service.cancel(checkoutId).unwrap().checkout.status)
        coVerifyCalled { checkoutRepository.save(started.cancel(startedAt).unwrap()) }
        coVerifyCalled { inventory.release(reservationId, startedAt) }
        coVerifyCalled { cartRepository.save(checkNotNull(held.heldBy(checkoutId)).endCheckout(startedAt)) }
    }

    @Test
    fun testCancelAgainReturnsTheEndedCheckoutWithoutChangingAnything() = runBlocking {
        val cancelled = stored(started.cancelled())

        assertEquals(cancelled, service.cancel(checkoutId).unwrap().checkout)
        coVerifyCalled(times = 0) { checkoutRepository.save(any()) }
    }

    @Test
    fun testCancelAfterExpiryRecordsThatItExpired() = runBlocking {
        val _ = stored(started)
        time = afterExpiry

        assertEquals(CheckoutStatus.Ended(EndReason.EXPIRED), service.cancel(checkoutId).unwrap().checkout.status)
        coVerifyCalled { inventory.release(reservationId, afterExpiry) }
    }

    @Test
    fun testCancelReportsUnknownCheckout() = runBlocking {
        val unknown = CheckoutId.random()

        assertEquals(CheckoutRefused(CheckoutNotFound(unknown)), service.cancel(unknown).getError())
    }

    @Test
    fun testCancelAfterCompleteFails() = runBlocking {
        val _ = stored(completing.completed())

        assertEquals(CheckoutRefused(CheckoutClosed(CheckoutStatus.Completed)), service.cancel(checkoutId).getError())
    }

    @Test
    fun testCancelWhilePayingIsRefused() = runBlocking {
        val _ = stored(completing)

        assertEquals(CheckoutRefused(CheckoutCompleting(checkoutId)), service.cancel(checkoutId).getError())
        coVerifyCalled(times = 0) { inventory.release(any(), any()) }
    }

    /** The processor's webhook saying it took the checkout's money */
    private fun captured(reference: String = checkoutId.toString()) =
        PaymentCaptured(
            sequenceNumber = 2,
            createdAt = startedAt,
            reference,
            idempotencyKey = "auth-1:capture",
            authorizationId = "auth-1",
            captureId = "capture-1",
            amount = usd(5000)
        )

    @Test
    fun testTheCaptureWebhookFinishesASaleThatsBeingPaidFor() = runBlocking {
        val _ = stored(completing)

        service.handle(captured()).unwrap()

        coVerifyCalled { inventory.finishStep(reservationId, startedAt) }
        coVerifyCalled { orderRepository.save(any()) }
        coVerifyCalled { checkoutRepository.save(checkNotNull(completing.completing).complete(startedAt)) }
    }

    @Test
    fun testACaptureWebhookForACompletedCheckoutChangesNothing() = runBlocking {
        val _ = stored(completing.completed())

        service.handle(captured()).unwrap()

        coVerifyCalled(times = 0) { orderRepository.save(any()) }
        coVerifyCalled(times = 0) { checkoutRepository.save(any()) }
    }

    @Test
    fun testMoneyTakenForACheckoutThatIsntBeingPaidForIsLeftForAPerson() = runBlocking {
        val _ = stored(started)
        val error = PaidCheckoutNotCompleting(checkoutId, CheckoutStatus.Active)

        assertEquals(Err(error), service.handle(captured()))
        coVerifyCalled(times = 0) { orderRepository.save(any()) }
        coVerifyCalled { serviceLog.recordError(error) }
    }

    @Test
    fun testWebhooksThatArentACheckoutsCaptureAreLeftAlone() = runBlocking {
        val authorized = PaymentAuthorized(
            sequenceNumber = 1,
            createdAt = startedAt,
            reference = checkoutId.toString(),
            idempotencyKey = "authorize",
            authorizationId = "auth-1",
            amount = usd(5000),
            method = card
        )

        service.handle(authorized).unwrap()
        service.handle(captured(reference = "not-a-checkout")).unwrap()

        coVerifyCalled(times = 0) { checkoutRepository.findById(any()) }
    }

    @Test
    fun testRecoveryLooksOnlyAtCheckoutsThatBeganPayingLongAgo() = runBlocking {
        coEvery { checkoutRepository.findCompleting(any()) } returns emptyList()

        assertEquals(emptyList(), service.recoverCompletions())
        coVerifyCalled { checkoutRepository.findCompleting(since = startedAt - 5.minutes) }
    }

    @Test
    fun testRecoveryFinishesASaleThatWasPaidFor() = runBlocking {
        val _ = stored(completing)
        coEvery { checkoutRepository.findCompleting(any()) } returns listOf(completing)
        coEvery { paymentProcessor.findCapture(checkoutId.toString()) } returns Ok(Capture("capture-1", "auth-1", usd(5000)))

        assertEquals(listOf<ServiceEvent>(CompletionsRecovered(startedAt, completed = 1, abandoned = 0)), service.recoverCompletions())
        coVerifyCalled { checkoutRepository.save(checkNotNull(completing.completing).complete(startedAt)) }
        coVerifyCalled { serviceLog.recordEvent(CompletionsRecovered(startedAt, completed = 1, abandoned = 0)) }
    }

    @Test
    fun testRecoveryReopensACheckoutThatWasntPaidFor() = runBlocking {
        val _ = stored(completing)
        coEvery { checkoutRepository.findCompleting(any()) } returns listOf(completing)

        assertEquals(listOf<ServiceEvent>(CompletionsRecovered(startedAt, completed = 0, abandoned = 1)), service.recoverCompletions())
        coVerifyCalled { inventory.unpin(reservationId) }
        coVerifyCalled { checkoutRepository.save(checkNotNull(completing.completing).abandon(startedAt)) }
    }

    @Test
    fun testRecoveryWaitsWhileTheProcessorCantSayWhetherItWasPaid() = runBlocking {
        coEvery { checkoutRepository.findCompleting(any()) } returns listOf(completing)
        coEvery { paymentProcessor.findCapture(checkoutId.toString()) } returns Err(PaymentUnavailable)

        assertEquals(emptyList(), service.recoverCompletions())
        coVerifyCalled(times = 0) { checkoutRepository.save(any()) }
    }

    @Test
    fun testRecoveryWaitsWhileAHoldCantBeVoided() = runBlocking {
        coEvery { checkoutRepository.findCompleting(any()) } returns listOf(completing)
        coEvery { paymentProcessor.findAuthorizations(checkoutId.toString()) } returns
            Ok(listOf(Authorization("auth-1", usd(5000), checkoutId.toString())))
        coEvery { paymentProcessor.void(any(), any()) } returns Err(PaymentUnavailable)

        assertEquals(emptyList(), service.recoverCompletions())
        coVerifyCalled(times = 0) { inventory.unpin(any()) }
        coVerifyCalled(times = 0) { checkoutRepository.save(any()) }
    }

    @Test
    fun testRecoveryReportsAFailureRatherThanThrowing() = runBlocking {
        val cause = IllegalStateException("Store unreachable")
        coEvery { checkoutRepository.findCompleting(any()) } throws cause

        assertEquals(listOf<ServiceEvent>(CompletionRecoveryFailed(startedAt, cause)), service.recoverCompletions())
        coVerifyCalled { serviceLog.recordError(CompletionRecoveryFailed(startedAt, cause)) }
    }

    /** A checkout like [started], with no stock behind it, due to expire a minute before [afterExpiry] */
    private fun due(): Checkout =
        Checkout.applyStarted(
            Checkout.create(
                CheckoutId.random(),
                cartId = CartId.random(),
                cartVersion = 1,
                reservationId = ReservationId.random(),
                lines = started.lines,
                expiresAt = afterExpiry - 1.minutes,
                at = startedAt
            )
        )

    @Test
    fun testExpiringWithNothingDueReportsNothing() = runBlocking {
        time = afterExpiry
        coEvery { inventory.expireReservations(afterExpiry) } returns 0
        coEvery { checkoutRepository.findDue(afterExpiry, null, Page.SIZE) } returns Page(emptyList(), next = null)

        assertEquals(emptyList(), service.expireReservations())
        coVerifyCalled(times = 0) { serviceLog.recordEvent(any()) }
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun testExpiringReleasesExpiredStockThenEndsEveryDueCheckoutAPageAtATimeAndReportsHowMany() = runBlocking {
        time = afterExpiry
        val first = due()
        val second = due()
        val after = CheckoutCursor(first.expiresAt, first.id)
        coEvery { inventory.expireReservations(afterExpiry) } returns 2
        coEvery { checkoutRepository.findDue(afterExpiry, null, Page.SIZE) } returns Page(listOf(first), next = after)
        coEvery { checkoutRepository.findDue(afterExpiry, after, Page.SIZE) } returns Page(listOf(second), next = null)

        assertEquals(listOf<ServiceEvent>(CheckoutsExpired(afterExpiry, 2)), service.expireReservations())
        coVerifyCalled { checkoutRepository.save(first.expire(afterExpiry).unwrap()) }
        coVerifyCalled { checkoutRepository.save(second.expire(afterExpiry).unwrap()) }
        coVerifyCalled { serviceLog.recordEvent(CheckoutsExpired(afterExpiry, 2)) }
    }

    @Test
    fun testACheckoutAnotherRequestChangedFirstIsPassedOverAndNotCounted() = runBlocking {
        time = afterExpiry
        val refused = due()
        val expiring = due()
        coEvery { inventory.expireReservations(afterExpiry) } returns 0
        coEvery { checkoutRepository.findDue(afterExpiry, null, Page.SIZE) } returns Page(listOf(refused, expiring), next = null)
        coEvery { checkoutRepository.save(refused.expire(afterExpiry).unwrap()) } returns Err(CheckoutVersionConflict(refused.id, 1, 1))

        assertEquals(listOf<ServiceEvent>(CheckoutsExpired(afterExpiry, 1)), service.expireReservations())
    }

    @Test
    fun testExpiringReportsAFailureAsAnErrorRatherThanThrowing() = runBlocking {
        val cause = IllegalStateException("Failed")
        coEvery { inventory.expireReservations(any()) } throws cause

        assertEquals(listOf<ServiceEvent>(CheckoutExpiryFailed(startedAt, cause)), service.expireReservations())
        coVerifyCalled { serviceLog.recordError(CheckoutExpiryFailed(startedAt, cause)) }
        coVerifyCalled(times = 0) { serviceLog.recordEvent(any()) }
    }

    @Test
    fun testExpiringLetsCancellationThrough() = runBlocking {
        coEvery { inventory.expireReservations(any()) } throws CancellationException("Cancelled")

        val _ = assertFailsWith<CancellationException> { service.expireReservations() }
    }
}
