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
import io.dfox.commerce.domain.inventory.ActiveReservationExists
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationClosed
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationNotFound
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
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartNotFound
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.checkout.CheckoutClosed
import io.dfox.commerce.domain.sales.checkout.CheckoutAlreadyExists
import io.dfox.commerce.domain.sales.checkout.CheckoutCursor
import io.dfox.commerce.domain.sales.checkout.CheckoutCompleting
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutNotFound
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.checkout.CheckoutVersionConflict
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderAlreadyExists
import io.dfox.commerce.domain.sales.order.OrderEvent

import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.domain.sales.order.OrderVersionConflict
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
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
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.NoCart
import io.dfox.commerce.domain.sales.shopper.Shopper
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.shopper.ShopperRepository
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.InsufficientStock
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.PaidCheckoutNotCompleting
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.PaymentRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.ProductsNotFound
import io.mockk.coEvery
import io.mockk.MockKMatcherScope
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import io.dfox.commerce.domain.inventory.InsufficientStock as RepositoryInsufficientStock

/**
 * What one request does with what each port tells it. Races between requests, and finishing what
 * a request that stopped part way left, depend on the real repositories, inventory and processor,
 * so they're tested on them in commerce-kafka, as CheckoutProcessTest.
 */
class CheckoutServiceTest {

    private val startedAt = Instant.parse("2026-01-01T12:00:00Z")
    private val holdDuration = 10.minutes
    private val afterExpiry = startedAt + holdDuration + 1.minutes
    private var time = startedAt

    private val cartRepository = mockk<CartRepository>()
    private val shopperRepository = mockk<ShopperRepository>()
    private val productRepository = mockk<ProductRepository>()
    private val inventory = mockk<Inventory>()
    private val checkoutRepository = mockk<CheckoutRepository>()
    private val orderRepository = mockk<OrderRepository>()
    private val paymentProcessor = mockk<PaymentProcessor>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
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

    private val productA = newProduct(ProductId.random(), "Product A")
    private val productB = newProduct(ProductId.random(), "Product B")
    private val cartId = CartId.random()
    private val shopperId = ShopperId.random()
    private val checkoutId = CheckoutId.random()
    private val reservationId = ReservationId.random()
    private val card = PaymentMethod("pm_card_visa")

    // Version 2, holding 2 of productA and 3 of productB, both at $10.00
    private val cart = Cart.applyCreate(cartId, shopperId, startedAt)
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

    // The order that paying for it places, with each product's details from the catalog
    private val placed = Order.place(
        id = OrderId(checkoutId.value),
        cartId,
        lines = listOf(orderLine(productA, 2), orderLine(productB, 3)),
        captureId = "capture-1",
        placedAt = startedAt
    )

    // The checkouts that recovery looks at began paying before this
    private val recoveryCutoff = startedAt - 5.minutes

    // Every event each repository saved, in order
    private val cartSaves = mutableListOf<CartEvent>()
    private val checkoutSaves = mutableListOf<CheckoutEvent>()
    private val orderSaves = mutableListOf<OrderEvent>()

    init {
        coEvery { cartRepository.findCart(any()) } returns null
        coEvery { cartRepository.findCart(cartId) } returns cart
        coEvery { cartRepository.save(capture(cartSaves)) } returns Ok(Unit)
        coEvery { shopperRepository.findShopper(any()) } returns null
        coEvery { shopperRepository.findShopper(shopperId) } returns Shopper.applyCreate(Shopper.create(shopperId, cartId, startedAt, signedIn = false))
        catalogHas(productA, productB)
        every { inventory.newReservationId(cartId.toString()) } returns reservationId
        coEvery { inventory.reserve(request, startedAt) } returns Ok(reservation)
        coEvery { inventory.release(reservationId, startedAt) } returns Ok(reservation)
        coEvery { inventory.release(reservationId, afterExpiry) } returns Ok(reservation)
        coEvery { inventory.pin(reservationId, startedAt) } returns Ok(pinned)
        coEvery { inventory.unpin(reservationId) } returns Ok(reservation)
        coEvery { inventory.finishStep(reservationId, startedAt) } returns Ok(pinned)
        coEvery { inventory.findReservation(reservationId) } returns pinned
        every { checkoutRepository.newId(cartId) } returns checkoutId
        coEvery { checkoutRepository.findOpen(cartId) } returns null
        coEvery { checkoutRepository.findById(any()) } returns null
        coEvery { checkoutRepository.save(capture(checkoutSaves)) } returns Ok(Unit)
        coEvery { orderRepository.findById(any()) } returns null
        coEvery { orderRepository.save(capture(orderSaves)) } returns Ok(Unit)
        coEvery { authorizingTheTotal() } returns Ok(Authorization("auth-1", usd(5000), checkoutId.toString()))
        coEvery { paymentProcessor.capture("auth-1", "auth-1:capture") } returns Ok(Capture("capture-1", "auth-1", usd(5000)))
        coEvery { paymentProcessor.findCapture(checkoutId.toString()) } returns Ok(null)
        coEvery { paymentProcessor.findAuthorizations(checkoutId.toString()) } returns Ok(emptyList())
        coEvery { paymentProcessor.void("auth-1", "auth-1:void") } returns Ok(Unit)
    }

    private fun usd(cents: Long) = Money.usd(cents).unwrap()

    /**
     * Authorizing the checkout's $50.00 on [card]. Its idempotency key ends with a random part, so
     * that a new attempt is a new authorization, and only the part before it can be matched.
     */
    private suspend fun MockKMatcherScope.authorizingTheTotal() =
        paymentProcessor.authorize(
            usd(5000),
            card,
            reference = checkoutId.toString(),
            idempotencyKey = match { key -> key.startsWith("$checkoutId:authorize:") }
        )


    /** A line of [placed], for [quantity] of [product] at $10.00 */
    private fun orderLine(product: Product, quantity: Int) =
        OrderLine(
            productId = product.id,
            sku = product.sku,
            translations = product.translations,
            quantity,
            unitPrice = usd(1000),
            photo = null
        )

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

    /** The event that ends paying for [completing] with the sale */
    private fun completedEvent() = checkNotNull(completing.completing).complete(startedAt)

    /** The event that ends paying for [completing] without a sale, leaving it active */
    private fun abandonedEvent() = checkNotNull(completing.completing).abandon(startedAt)

    @Test
    fun `start reserves everything in the cart and records the checkout at today's prices`() = runBlocking {
        val checkout = service.start(shopperId).unwrap().checkout

        assertEquals(started, checkout)
        coVerifyCalled { inventory.reserve(request, startedAt) }
        assertEquals(listOf<CheckoutEvent>(startedEvent), checkoutSaves)
    }

    @Test
    fun `start holds the cart so that it cannot change`() = runBlocking {
        val _ = service.start(shopperId).unwrap()

        assertEquals(listOf<CartEvent>(cart.startCheckout(checkoutId, startedAt).unwrap()), cartSaves)
    }

    @Test
    fun `start fixes the current prices`() = runBlocking {
        catalogHas(productA.withPrice(1500), productB)

        val checkout = service.start(shopperId).unwrap().checkout

        assertEquals(listOf(usd(1500), usd(1000)), checkout.lines.map { it.unitPrice })
        assertEquals(usd(6000), checkout.total)
    }

    @Test
    fun `start returns the active checkout`() = runBlocking {
        val _ = stored(started)

        assertEquals(started, service.start(shopperId).unwrap().checkout)
        coVerifyCalled(times = 0) { inventory.reserve(any(), any()) }
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun `start reports a shopper whose cart expired as having none`() = runBlocking {
        coEvery { cartRepository.findCart(cartId) } returns null

        assertEquals(NoCart(shopperId), service.start(shopperId).getError())
        coVerifyCalled { serviceLog.recordError(NoCart(shopperId)) }
    }

    @Test
    fun `start reports empty cart`() = runBlocking {
        coEvery { cartRepository.findCart(cartId) } returns Cart.applyCreate(cartId, shopperId, startedAt)

        assertEquals(CartEmpty(cartId), service.start(shopperId).getError())
    }

    @Test
    fun `start reports every missing product without reserving`() = runBlocking {
        catalogHas()

        assertEquals(ProductsNotFound(cartId, setOf(productA.id, productB.id)), service.start(shopperId).getError())
        coVerifyCalled(times = 0) { inventory.reserve(any(), any()) }
    }

    @Test
    fun `start reports only the products that are missing`() = runBlocking {
        catalogHas(productA)

        assertEquals(ProductsNotFound(cartId, setOf(productB.id)), service.start(shopperId).getError())
    }

    @Test
    fun `start names short items from the products it already found`() = runBlocking {
        coEvery { inventory.reserve(request, startedAt) } returns
            Err(RepositoryInsufficientStock(listOf(StockShortage(productA.id, requested = 2, available = 1))))

        assertEquals(
            InsufficientStock(listOf(ProductShortage(productA.id, productA.translations, requested = 2, available = 1))),
            service.start(shopperId).getError()
        )
        coVerifyCalled(times = 1) { productRepository.findByIds(any()) }
        coVerifyCalled(times = 0) { checkoutRepository.save(any()) }
    }

    @Test
    fun `start after expiry ends the expired checkout and starts a new one`() = runBlocking {
        val _ = stored(started)
        val next = CheckoutId.random()
        every { checkoutRepository.newId(cartId) } returns next
        val nextRequest = request.copy(expiresAt = afterExpiry + holdDuration)
        coEvery { inventory.reserve(nextRequest, afterExpiry) } returns Ok(reservationFor(nextRequest))
        time = afterExpiry

        val checkout = service.start(shopperId).unwrap().checkout

        assertEquals(next, checkout.id)
        assertEquals(afterExpiry + holdDuration, checkout.expiresAt)
        coVerifyCalled { inventory.release(reservationId, afterExpiry) }
        coVerifyCalled { inventory.reserve(nextRequest, afterExpiry) }
        val restarted = Checkout.create(
            next,
            cartId = cartId,
            cartVersion = 4,
            reservationId = reservationId,
            lines = started.lines,
            expiresAt = afterExpiry + holdDuration,
            at = afterExpiry
        )
        assertEquals(listOf<CheckoutEvent>(started.expire(afterExpiry).unwrap(), restarted), checkoutSaves)
        val ended = checkNotNull(held.heldBy(checkoutId)).endCheckout(afterExpiry)
        val released = held.applyEvent(ended)
        assertEquals(listOf<CartEvent>(ended, released.startCheckout(next, afterExpiry).unwrap()), cartSaves)
    }

    @Test
    fun `start ends its checkout and releases the stock when the cart changes before it is held`() = runBlocking {
        val conflict = CartVersionConflict(cartId, 3, 3)
        coEvery { cartRepository.save(cart.startCheckout(checkoutId, startedAt).unwrap()) } returns Err(conflict)

        assertEquals(CartRefused(conflict), service.start(shopperId).getError())
        assertEquals(listOf<CheckoutEvent>(startedEvent, started.endForCartChange(startedAt).unwrap()), checkoutSaves)
        coVerifyCalled { inventory.release(reservationId, startedAt) }
    }

    @Test
    fun `start throws when its checkout's cart goes missing`() = runBlocking {
        val _ = stored(started)
        // Found when the start begins, then gone when the checkout looks for it, which carts never are
        coEvery { cartRepository.findCart(cartId) } returnsMany listOf(held, null)

        val error = assertFailsWith<IllegalStateException> { service.start(shopperId) }

        assertEquals("Cart $cartId of checkout $checkoutId is missing", error.message)
    }

    @Test
    fun `start throws when an unheld checkout's reservation is missing`() = runBlocking {
        val _ = stored(started)
        coEvery { cartRepository.findCart(cartId) } returns cart
        coEvery { inventory.findReservation(reservationId) } returns null

        val error = assertFailsWith<IllegalStateException> { service.start(shopperId) }

        assertEquals("Reservation $reservationId of checkout $checkoutId is missing", error.message)
    }

    @Test
    fun `start throws when a stranded checkout ends but its stock can't be given back`() = runBlocking {
        val _ = stored(started)
        // Version 3, changed since the checkout recorded version 2, and not held by it
        val changed = cart.applyEvent(cart.addItem(ProductId.random(), 0, 1, startedAt).unwrap())
        coEvery { cartRepository.findCart(cartId) } returns changed
        // Long enough after the reservation was asked for that the request that started it has stopped
        time = startedAt + 2.minutes
        val refused = ReservationNotFound(reservationId)
        coEvery { inventory.release(reservationId, time) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.start(shopperId) }

        assertEquals(
            "Could not release $reservationId for checkout $checkoutId, which ended: $refused",
            error.message
        )
        assertEquals(listOf<CheckoutEvent>(started.endForCartChange(time).unwrap()), checkoutSaves)
    }

    @Test
    fun `start throws when the cart is held by a checkout that doesn't exist`() = runBlocking {
        coEvery { cartRepository.findCart(cartId) } returns held

        val error = assertFailsWith<IllegalStateException> { service.start(shopperId) }

        assertEquals("Cart $cartId is held by checkout $checkoutId, which doesn't exist", error.message)
    }

    @Test
    fun `start throws when the cart is still held by a completed checkout`() = runBlocking {
        coEvery { cartRepository.findCart(cartId) } returns held
        coEvery { checkoutRepository.findById(checkoutId) } returns completing.completed()

        val error = assertFailsWith<IllegalStateException> { service.start(shopperId) }

        assertEquals("Checkout $checkoutId completed but still holds cart $cartId", error.message)
    }

    @Test
    fun `start throws when an expired checkout's stock can't be given back`() = runBlocking {
        coEvery { cartRepository.findCart(cartId) } returns held
        coEvery { checkoutRepository.findById(checkoutId) } returns started
        time = afterExpiry
        val refused = ReservationNotFound(reservationId)
        coEvery { inventory.release(reservationId, afterExpiry) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.start(shopperId) }

        assertEquals(
            "Could not release $reservationId for ended checkout $checkoutId: $refused",
            error.message
        )
        assertEquals(listOf<CheckoutEvent>(started.expire(afterExpiry).unwrap()), checkoutSaves)
    }

    @Test
    fun `start throws when reserving refuses for a reason it never gives`() = runBlocking {
        val refused = ReservationNotFound(reservationId)
        coEvery { inventory.reserve(request, startedAt) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.start(shopperId) }

        assertEquals("Unexpected error reserving for cart $cartId: $refused", error.message)
    }

    @Test
    fun `start throws when a reservation that no checkout holds can't be released`() = runBlocking {
        // Long enough after the reservation was asked for that the request that made it has stopped
        time = startedAt + 2.minutes
        coEvery { inventory.reserve(request.copy(expiresAt = time + holdDuration), time) } returns
            Err(ActiveReservationExists(reservation))
        val refused = ReservationNotFound(reservationId)
        coEvery { inventory.release(reservationId, time) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.start(shopperId) }

        assertEquals("Could not release $reservationId, which no checkout holds: $refused", error.message)
    }

    @Test
    fun `start throws when its new checkout can't be saved`() = runBlocking {
        val refused = CheckoutAlreadyExists(checkoutId)
        coEvery { checkoutRepository.save(startedEvent) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.start(shopperId) }

        assertEquals("Could not save new checkout $checkoutId: $refused", error.message)
    }

    @Test
    fun `start throws when the checkout it ends for a cart change can't be saved`() = runBlocking {
        coEvery { cartRepository.save(cart.startCheckout(checkoutId, startedAt).unwrap()) } returns
            Err(CartVersionConflict(cartId, 3, 3))
        val refused = CheckoutVersionConflict(checkoutId, 1, 1)
        coEvery { checkoutRepository.save(started.endForCartChange(startedAt).unwrap()) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.start(shopperId) }

        assertEquals("Could not save CheckoutEnded for checkout $checkoutId: $refused", error.message)
    }

    @Test
    fun `start throws when the stock of the checkout it ends for a cart change can't be given back`() = runBlocking {
        coEvery { cartRepository.save(cart.startCheckout(checkoutId, startedAt).unwrap()) } returns
            Err(CartVersionConflict(cartId, 3, 3))
        val refused = ReservationNotFound(reservationId)
        coEvery { inventory.release(reservationId, startedAt) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.start(shopperId) }

        assertEquals("Could not release reservation $reservationId, which this request made: $refused", error.message)
    }

    @Test
    fun `start returns a stranded checkout whose cart another request held for it first`() = runBlocking {
        val _ = stored(started)
        // Long enough after the reservation was asked for that the request that started it has stopped
        time = startedAt + 2.minutes
        // Not held when it's read, and held by the time holding it is refused
        coEvery { cartRepository.findCart(cartId) } returnsMany listOf(cart, cart, held)
        coEvery { cartRepository.save(cart.startCheckout(checkoutId, time).unwrap()) } returns
            Err(CartVersionConflict(cartId, 3, 3))

        assertEquals(started, service.start(shopperId).unwrap().checkout)
        assertEquals(emptyList(), checkoutSaves)
    }

    @Test
    fun `find active is null for a cart without a checkout`() = runBlocking {
        assertNull(service.findActive(shopperId).unwrap())
    }

    @Test
    fun `find active finds the cart's checkout until it expires`() = runBlocking {
        val _ = stored(started)

        assertEquals(started, service.findActive(shopperId).unwrap()?.checkout)

        time = afterExpiry
        assertNull(service.findActive(shopperId).unwrap())
    }

    @Test
    fun `find active refuses a shopper with no cart`() = runBlocking {
        val unknown = ShopperId.random()

        assertEquals(NoCart(unknown), service.findActive(unknown).getError())
    }

    @Test
    fun `complete takes the total then records the sale`() = runBlocking {
        val _ = stored(started)

        val checkout = service.complete(shopperId, checkoutId, card).unwrap().checkout

        assertEquals(CheckoutStatus.Completed, checkout.status)
        coVerifyCalled { inventory.pin(reservationId, startedAt) }
        coVerifyCalled { authorizingTheTotal() }
        coVerifyCalled { paymentProcessor.capture("auth-1", "auth-1:capture") }
        assertEquals(listOf<CheckoutEvent>(started.beginCompletion(startedAt).unwrap(), completedEvent()), checkoutSaves)
        assertEquals(listOf<CartEvent>(checkNotNull(held.heldBy(checkoutId)).checkOut(startedAt)), cartSaves)
        assertEquals(listOf<OrderEvent>(placed), orderSaves)
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun `the order keeps the product details at the checkouts fixed prices`() = runBlocking {
        val _ = stored(started)
        catalogHas(productA.withPrice(9999), productB)

        val _ = service.complete(shopperId, checkoutId, card).unwrap()

        assertEquals(listOf<OrderEvent>(placed), orderSaves)
    }

    @Test
    fun `complete again returns the completed checkout without paying`() = runBlocking {
        val completed = stored(completing.completed())

        assertEquals(completed, service.complete(shopperId, checkoutId, card).unwrap().checkout)
        coVerifyCalled(times = 0) { paymentProcessor.authorize(any(), any(), any(), any()) }
    }

    @Test
    fun `complete reports unknown checkout`() = runBlocking {
        val unknown = CheckoutId.random()

        assertEquals(CheckoutRefused(CheckoutNotFound(unknown)), service.complete(shopperId, unknown, card).getError())
    }

    @Test
    fun `complete after expiry fails and returns the stock`() = runBlocking {
        val _ = stored(started)
        time = afterExpiry

        assertEquals(CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.EXPIRED))), service.complete(shopperId, checkoutId, card).getError())
        coVerifyCalled { inventory.release(reservationId, afterExpiry) }
        coVerifyCalled(times = 0) { paymentProcessor.authorize(any(), any(), any(), any()) }
    }

    @Test
    fun `complete after cancel fails`() = runBlocking {
        val _ = stored(started.cancelled())

        assertEquals(CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.CANCELLED))), service.complete(shopperId, checkoutId, card).getError())
    }

    @Test
    fun `stock that ran out as paying began ends the attempt as expired`() = runBlocking {
        val _ = stored(started)
        coEvery { inventory.pin(reservationId, startedAt) } returns Err(ReservationClosed(ReservationStatus.Released(ReleaseReason.EXPIRED)))

        assertEquals(CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.EXPIRED))), service.complete(shopperId, checkoutId, card).getError())
        assertEquals(listOf<CheckoutEvent>(started.beginCompletion(startedAt).unwrap(), abandonedEvent()), checkoutSaves)
        coVerifyCalled(times = 0) { paymentProcessor.authorize(any(), any(), any(), any()) }
    }

    @Test
    fun `complete reports every missing product without taking money`() = runBlocking {
        val _ = stored(started)
        catalogHas()

        assertEquals(ProductsNotFound(cartId, setOf(productA.id, productB.id)), service.complete(shopperId, checkoutId, card).getError())
        coVerifyCalled { inventory.unpin(reservationId) }
        assertEquals(listOf<CheckoutEvent>(started.beginCompletion(startedAt).unwrap(), abandonedEvent()), checkoutSaves)
        coVerifyCalled(times = 0) { paymentProcessor.authorize(any(), any(), any(), any()) }
    }

    @Test
    fun `a declined card leaves the checkout active for another card`() = runBlocking {
        val _ = stored(started)
        val declined = PaymentDeclined(DeclineReason.INSUFFICIENT_FUNDS)
        coEvery { authorizingTheTotal() } returns Err(declined)

        assertEquals(PaymentRefused(declined), service.complete(shopperId, checkoutId, card).getError())
        coVerifyCalled { inventory.unpin(reservationId) }
        assertEquals(listOf<CheckoutEvent>(started.beginCompletion(startedAt).unwrap(), abandonedEvent()), checkoutSaves)
        coVerifyCalled(times = 0) { orderRepository.save(any()) }
        coVerifyCalled { serviceLog.recordError(PaymentRefused(declined)) }
    }

    @Test
    fun `an unavailable processor leaves the checkout active`() = runBlocking {
        val _ = stored(started)
        coEvery { authorizingTheTotal() } returns Err(PaymentUnavailable)

        assertEquals(PaymentRefused(PaymentUnavailable), service.complete(shopperId, checkoutId, card).getError())
        assertEquals(listOf<CheckoutEvent>(started.beginCompletion(startedAt).unwrap(), abandonedEvent()), checkoutSaves)
    }

    @Test
    fun `an authorization whose answer was lost is voided`() = runBlocking {
        val _ = stored(started)
        coEvery { authorizingTheTotal() } returns Err(PaymentUnavailable)
        coEvery { paymentProcessor.findAuthorizations(checkoutId.toString()) } returns
            Ok(listOf(Authorization("auth-1", usd(5000), checkoutId.toString())))

        assertEquals(PaymentRefused(PaymentUnavailable), service.complete(shopperId, checkoutId, card).getError())
        coVerifyCalled { paymentProcessor.void("auth-1", "auth-1:void") }
    }

    @Test
    fun `a capture that fails voids the hold and leaves the checkout active`() = runBlocking {
        val _ = stored(started)
        coEvery { paymentProcessor.capture("auth-1", "auth-1:capture") } returns Err(PaymentUnavailable)
        coEvery { paymentProcessor.findAuthorizations(checkoutId.toString()) } returns
            Ok(listOf(Authorization("auth-1", usd(5000), checkoutId.toString())))

        assertEquals(PaymentRefused(PaymentUnavailable), service.complete(shopperId, checkoutId, card).getError())
        coVerifyCalled { paymentProcessor.void("auth-1", "auth-1:void") }
        assertEquals(listOf<CheckoutEvent>(started.beginCompletion(startedAt).unwrap(), abandonedEvent()), checkoutSaves)
    }

    @Test
    fun `a capture whose answer was lost still completes the sale`() = runBlocking {
        val _ = stored(started)
        coEvery { checkoutRepository.findById(checkoutId) } returnsMany listOf(started, completing.completed())
        coEvery { paymentProcessor.capture("auth-1", "auth-1:capture") } returns Err(PaymentUnavailable)
        coEvery { paymentProcessor.findCapture(checkoutId.toString()) } returns Ok(Capture("capture-1", "auth-1", usd(5000)))

        assertEquals(CheckoutStatus.Completed, service.complete(shopperId, checkoutId, card).unwrap().checkout.status)
        assertEquals(listOf<OrderEvent>(placed), orderSaves)
        coVerifyCalled(times = 0) { paymentProcessor.void(any(), any()) }
    }

    @Test
    fun `a failed payment the processor can't explain stays completing until recovery settles it`() = runBlocking {
        val _ = stored(started)
        coEvery { paymentProcessor.capture("auth-1", "auth-1:capture") } returns Err(PaymentUnavailable)
        coEvery { paymentProcessor.findCapture(checkoutId.toString()) } returns Err(PaymentUnavailable)

        assertEquals(PaymentRefused(PaymentUnavailable), service.complete(shopperId, checkoutId, card).getError())
        // Its hold may still be on the card, so it isn't let go until the processor can say
        coVerifyCalled(times = 0) { inventory.unpin(any()) }
        assertEquals(listOf<CheckoutEvent>(started.beginCompletion(startedAt).unwrap()), checkoutSaves)
    }

    @Test
    fun `complete throws when an expired checkout's stock can't be given back`() = runBlocking {
        val _ = stored(started)
        time = afterExpiry
        val refused = ReservationNotFound(reservationId)
        coEvery { inventory.release(reservationId, afterExpiry) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.complete(shopperId, checkoutId, card) }

        assertEquals("Could not release $reservationId for expired checkout $checkoutId: $refused", error.message)
    }

    @Test
    fun `complete throws when pinning refuses for a reason other than the stock running out`() = runBlocking {
        val _ = stored(started)
        val refused = ReservationNotFound(reservationId)
        coEvery { inventory.pin(reservationId, startedAt) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.complete(shopperId, checkoutId, card) }

        assertEquals("Could not pin $reservationId for checkout $checkoutId: $refused", error.message)
    }

    @Test
    fun `complete throws when a checkout whose products are missing can't unpin its stock`() = runBlocking {
        val _ = stored(started)
        catalogHas()
        val refused = ReservationNotFound(reservationId)
        coEvery { inventory.unpin(reservationId) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.complete(shopperId, checkoutId, card) }

        assertEquals("Could not unpin $reservationId for checkout $checkoutId: $refused", error.message)
    }

    @Test
    fun `complete throws when a sale the processor says was paid for has no checkout`() = runBlocking {
        val _ = stored(started)
        // Found when paying begins, then gone once the sale is finished, which checkouts never are
        coEvery { checkoutRepository.findById(checkoutId) } returnsMany listOf(started, null)
        coEvery { paymentProcessor.capture("auth-1", "auth-1:capture") } returns Err(PaymentUnavailable)
        coEvery { paymentProcessor.findCapture(checkoutId.toString()) } returns Ok(Capture("capture-1", "auth-1", usd(5000)))

        val error = assertFailsWith<IllegalStateException> { service.complete(shopperId, checkoutId, card) }

        assertEquals("Completed checkout $checkoutId is missing", error.message)
    }

    @Test
    fun `complete finishes the sale when its cart was checked out and then merged away`() = runBlocking {
        val _ = stored(started)
        // Found when the checkout's owner is checked and when paying begins, then gone, as when the
        // other finisher checked it out and the shopper signed in and merged it
        coEvery { cartRepository.findCart(cartId) } returnsMany listOf(held, held, null)

        assertEquals(CheckoutStatus.Completed, service.complete(shopperId, checkoutId, card).unwrap().checkout.status)
        assertEquals(emptyList(), cartSaves)
    }

    @Test
    fun `complete throws when a cart its checkout still holds can't be checked out`() = runBlocking {
        val _ = stored(started)
        val refused = CartVersionConflict(cartId, 3, 3)
        coEvery { cartRepository.save(checkNotNull(held.heldBy(checkoutId)).checkOut(startedAt)) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.complete(shopperId, checkoutId, card) }

        assertEquals("Could not check out cart $cartId, which only its checkout can change: $refused", error.message)
    }

    @Test
    fun `complete finishes the sale when the webhook checked out its cart first`() = runBlocking {
        val _ = stored(started)
        coEvery { cartRepository.save(checkNotNull(held.heldBy(checkoutId)).checkOut(startedAt)) } returns
            Err(CartVersionConflict(cartId, 3, 3))
        // Held while paying, and let go by the time checking it out is refused
        coEvery { cartRepository.findCart(cartId) } returnsMany listOf(held, held, cart)

        assertEquals(CheckoutStatus.Completed, service.complete(shopperId, checkoutId, card).unwrap().checkout.status)
    }

    @Test
    fun `complete throws when its order is refused for a reason other than already existing`() = runBlocking {
        val _ = stored(started)
        val refused = OrderVersionConflict(OrderId(checkoutId.value), 0, 0)
        coEvery { orderRepository.save(placed) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.complete(shopperId, checkoutId, card) }

        assertEquals("Could not place order $checkoutId, whose ID only this checkout uses: $refused", error.message)
    }

    @Test
    fun `complete finishes the sale when the webhook placed its order first`() = runBlocking {
        val _ = stored(started)
        coEvery { orderRepository.save(placed) } returns Err(OrderAlreadyExists(OrderId(checkoutId.value)))

        assertEquals(CheckoutStatus.Completed, service.complete(shopperId, checkoutId, card).unwrap().checkout.status)
    }

    @Test
    fun `complete throws when a checkout it's paying for can't be completed and isn't`() = runBlocking {
        val _ = stored(started)
        val refused = CheckoutVersionConflict(checkoutId, 2, 2)
        coEvery { checkoutRepository.save(completedEvent()) } returns Err(refused)
        coEvery { checkoutRepository.findById(checkoutId) } returnsMany listOf(started, completing)

        val error = assertFailsWith<IllegalStateException> { service.complete(shopperId, checkoutId, card) }

        assertEquals("Could not complete checkout $checkoutId, which only completing can change: $refused", error.message)
    }

    @Test
    fun `complete returns the checkout the webhook completed first`() = runBlocking {
        val _ = stored(started)
        coEvery { checkoutRepository.save(completedEvent()) } returns Err(CheckoutVersionConflict(checkoutId, 2, 2))
        val completed = completing.completed()
        coEvery { checkoutRepository.findById(checkoutId) } returnsMany listOf(started, completed)

        assertEquals(completed, service.complete(shopperId, checkoutId, card).unwrap().checkout)
    }

    @Test
    fun `cancel ends the checkout and lets the stock and the cart go`() = runBlocking {
        val _ = stored(started)

        assertEquals(CheckoutStatus.Ended(EndReason.CANCELLED), service.cancel(shopperId, checkoutId).unwrap().checkout.status)
        coVerifyCalled { inventory.release(reservationId, startedAt) }
        assertEquals(listOf<CheckoutEvent>(started.cancel(startedAt).unwrap()), checkoutSaves)
        assertEquals(listOf<CartEvent>(checkNotNull(held.heldBy(checkoutId)).endCheckout(startedAt)), cartSaves)
    }

    @Test
    fun `cancel again returns the ended checkout without changing anything`() = runBlocking {
        val cancelled = stored(started.cancelled())

        assertEquals(cancelled, service.cancel(shopperId, checkoutId).unwrap().checkout)
        coVerifyCalled(times = 0) { checkoutRepository.save(any()) }
    }

    @Test
    fun `cancel after expiry records that it expired`() = runBlocking {
        val _ = stored(started)
        time = afterExpiry

        assertEquals(CheckoutStatus.Ended(EndReason.EXPIRED), service.cancel(shopperId, checkoutId).unwrap().checkout.status)
        coVerifyCalled { inventory.release(reservationId, afterExpiry) }
        assertEquals(listOf<CheckoutEvent>(started.expire(afterExpiry).unwrap()), checkoutSaves)
    }

    @Test
    fun `complete and cancel refuse another shopper's checkout as not found`() = runBlocking {
        val _ = stored(started)
        val other = ShopperId.random()
        coEvery { shopperRepository.findShopper(other) } returns Shopper.applyCreate(Shopper.create(other, CartId.random(), startedAt, signedIn = false))

        assertEquals(CheckoutRefused(CheckoutNotFound(checkoutId)), service.complete(other, checkoutId, card).getError())
        assertEquals(CheckoutRefused(CheckoutNotFound(checkoutId)), service.cancel(other, checkoutId).getError())
        assertEquals(emptyList(), checkoutSaves)
    }

    @Test
    fun `a checkout moves with its cart to the account the shopper signed in to`() = runBlocking {
        val _ = stored(started)
        val account = ShopperId.random()
        val moved = held.applyEvent(held.changeOwner(account, startedAt).unwrap())
        coEvery { cartRepository.findCart(cartId) } returns moved

        assertEquals(CheckoutRefused(CheckoutNotFound(checkoutId)), service.cancel(shopperId, checkoutId).getError())
        assertEquals(CheckoutStatus.Ended(EndReason.CANCELLED), service.cancel(account, checkoutId).unwrap().checkout.status)
    }

    @Test
    fun `cancel reports unknown checkout`() = runBlocking {
        val unknown = CheckoutId.random()

        assertEquals(CheckoutRefused(CheckoutNotFound(unknown)), service.cancel(shopperId, unknown).getError())
    }

    @Test
    fun `cancel after complete fails`() = runBlocking {
        val _ = stored(completing.completed())

        assertEquals(CheckoutRefused(CheckoutClosed(CheckoutStatus.Completed)), service.cancel(shopperId, checkoutId).getError())
    }

    @Test
    fun `cancel while paying is refused`() = runBlocking {
        val _ = stored(completing)

        assertEquals(CheckoutRefused(CheckoutCompleting(checkoutId)), service.cancel(shopperId, checkoutId).getError())
        coVerifyCalled(times = 0) { inventory.release(any(), any()) }
    }

    @Test
    fun `cancel leaves a cart that something else let go first`() = runBlocking {
        val _ = stored(started)
        coEvery { cartRepository.findCart(cartId) } returns cart

        assertEquals(CheckoutStatus.Ended(EndReason.CANCELLED), service.cancel(shopperId, checkoutId).unwrap().checkout.status)
        assertEquals(emptyList(), cartSaves)
    }

    @Test
    fun `cancel throws when the ended checkout's stock can't be given back`() = runBlocking {
        val _ = stored(started)
        val refused = ReservationNotFound(reservationId)
        coEvery { inventory.release(reservationId, startedAt) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.cancel(shopperId, checkoutId) }

        assertEquals("Could not release $reservationId for ended checkout $checkoutId: $refused", error.message)
    }

    @Test
    fun `cancel throws when a checkout that conflicted has gone missing`() = runBlocking {
        val _ = stored(started)
        coEvery { checkoutRepository.save(started.cancel(startedAt).unwrap()) } returns
            Err(CheckoutVersionConflict(checkoutId, 1, 1))
        // Found when cancelling begins, then gone when the conflict is looked into, which checkouts never are
        coEvery { checkoutRepository.findById(checkoutId) } returnsMany listOf(started, null)

        val error = assertFailsWith<IllegalStateException> { service.cancel(shopperId, checkoutId) }

        assertEquals("Checkout $checkoutId is missing after a version conflict", error.message)
    }

    @Test
    fun `cancel throws when the checkout conflicts on every attempt`() = runBlocking {
        val _ = stored(started)
        coEvery { checkoutRepository.save(started.cancel(startedAt).unwrap()) } returns
            Err(CheckoutVersionConflict(checkoutId, 1, 1))

        val error = assertFailsWith<IllegalStateException> { service.cancel(shopperId, checkoutId) }

        assertEquals("Checkout $checkoutId kept changing while it was being changed", error.message)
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
    fun `the capture webhook finishes a sale that's being paid for`() = runBlocking {
        val _ = stored(completing)

        service.handle(captured()).unwrap()

        coVerifyCalled { inventory.finishStep(reservationId, startedAt) }
        assertEquals(listOf<OrderEvent>(placed), orderSaves)
        assertEquals(listOf<CheckoutEvent>(completedEvent()), checkoutSaves)
    }

    @Test
    fun `a capture webhook for a completed checkout changes nothing`() = runBlocking {
        val _ = stored(completing.completed())

        service.handle(captured()).unwrap()

        coVerifyCalled(times = 0) { orderRepository.save(any()) }
        coVerifyCalled(times = 0) { checkoutRepository.save(any()) }
    }

    @Test
    fun `money taken for a checkout that isn't being paid for is left for a person`() = runBlocking {
        val _ = stored(started)
        val error = PaidCheckoutNotCompleting(checkoutId, CheckoutStatus.Active)

        assertEquals(Err(error), service.handle(captured()))
        coVerifyCalled(times = 0) { orderRepository.save(any()) }
        coVerifyCalled { serviceLog.recordError(error) }
    }

    @Test
    fun `webhooks that aren't a checkout's capture are left alone`() = runBlocking {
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
    fun `a capture webhook for a checkout that doesn't exist changes nothing`() = runBlocking {
        service.handle(captured(reference = CheckoutId.random().toString())).unwrap()

        coVerifyCalled(times = 0) { orderRepository.save(any()) }
        coVerifyCalled(times = 0) { checkoutRepository.save(any()) }
    }

    @Test
    fun `money taken for a checkout that ended is left for a person`() = runBlocking {
        val _ = stored(started.cancelled())

        assertEquals(
            Err(PaidCheckoutNotCompleting(checkoutId, CheckoutStatus.Ended(EndReason.CANCELLED))),
            service.handle(captured())
        )
        coVerifyCalled(times = 0) { orderRepository.save(any()) }
    }

    @Test
    fun `the capture webhook throws when a paid checkout's pinning can't be finished`() = runBlocking {
        val _ = stored(completing)
        val refused = ReservationNotFound(reservationId)
        coEvery { inventory.finishStep(reservationId, startedAt) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.handle(captured()) }

        assertEquals("Could not finish pinning $reservationId for paid checkout $checkoutId: $refused", error.message)
    }

    @Test
    fun `the capture webhook throws when a paid checkout's products are missing`() = runBlocking {
        val _ = stored(completing)
        catalogHas()

        val error = assertFailsWith<IllegalStateException> { service.handle(captured()) }

        val missing = ProductsNotFound(cartId, setOf(productA.id, productB.id))
        assertEquals("Paid checkout $checkoutId can't find its products: $missing", error.message)
    }

    @Test
    fun `recovery looks only at checkouts that began paying long ago`() = runBlocking {
        coEvery { checkoutRepository.findCompleting(since = recoveryCutoff) } returns emptyList()

        assertEquals(emptyList(), service.recoverCompletions())
    }

    @Test
    fun `recovery finishes a sale that was paid for`() = runBlocking {
        val _ = stored(completing)
        coEvery { checkoutRepository.findCompleting(since = recoveryCutoff) } returns listOf(completing)
        coEvery { paymentProcessor.findCapture(checkoutId.toString()) } returns Ok(Capture("capture-1", "auth-1", usd(5000)))

        assertEquals(listOf<ServiceEvent>(CompletionsRecovered(startedAt, completed = 1, abandoned = 0)), service.recoverCompletions())
        assertEquals(listOf<OrderEvent>(placed), orderSaves)
        assertEquals(listOf<CheckoutEvent>(completedEvent()), checkoutSaves)
        coVerifyCalled { serviceLog.recordEvent(CompletionsRecovered(startedAt, completed = 1, abandoned = 0)) }
    }

    @Test
    fun `recovery reopens a checkout that wasn't paid for`() = runBlocking {
        val _ = stored(completing)
        coEvery { checkoutRepository.findCompleting(since = recoveryCutoff) } returns listOf(completing)

        assertEquals(listOf<ServiceEvent>(CompletionsRecovered(startedAt, completed = 0, abandoned = 1)), service.recoverCompletions())
        coVerifyCalled { inventory.unpin(reservationId) }
        assertEquals(listOf<CheckoutEvent>(abandonedEvent()), checkoutSaves)
    }

    @Test
    fun `recovery waits while the processor can't say whether it was paid`() = runBlocking {
        coEvery { checkoutRepository.findCompleting(since = recoveryCutoff) } returns listOf(completing)
        coEvery { paymentProcessor.findCapture(checkoutId.toString()) } returns Err(PaymentUnavailable)

        assertEquals(emptyList(), service.recoverCompletions())
        coVerifyCalled(times = 0) { checkoutRepository.save(any()) }
    }

    @Test
    fun `recovery waits while a hold can't be voided`() = runBlocking {
        coEvery { checkoutRepository.findCompleting(since = recoveryCutoff) } returns listOf(completing)
        coEvery { paymentProcessor.findAuthorizations(checkoutId.toString()) } returns
            Ok(listOf(Authorization("auth-1", usd(5000), checkoutId.toString())))
        coEvery { paymentProcessor.void("auth-1", "auth-1:void") } returns Err(PaymentUnavailable)

        assertEquals(emptyList(), service.recoverCompletions())
        coVerifyCalled(times = 0) { inventory.unpin(any()) }
        coVerifyCalled(times = 0) { checkoutRepository.save(any()) }
    }

    @Test
    fun `recovery reports a failure rather than throwing`() = runBlocking {
        val cause = IllegalStateException("Store unreachable")
        coEvery { checkoutRepository.findCompleting(since = recoveryCutoff) } throws cause

        assertEquals(listOf<ServiceEvent>(CompletionRecoveryFailed(startedAt, cause)), service.recoverCompletions())
        coVerifyCalled { serviceLog.recordError(CompletionRecoveryFailed(startedAt, cause)) }
    }

    @Test
    fun `recovery lets cancellation through`() = runBlocking {
        coEvery { checkoutRepository.findCompleting(since = recoveryCutoff) } throws CancellationException("Cancelled")

        val _ = assertFailsWith<CancellationException> { service.recoverCompletions() }
    }

    @Test
    fun `recovery finishes an unpin that stopped part way`() = runBlocking {
        val _ = stored(completing)
        coEvery { checkoutRepository.findCompleting(since = recoveryCutoff) } returns listOf(completing)
        // No longer pinned, since the unpin began
        coEvery { inventory.findReservation(reservationId) } returns reservation

        assertEquals(listOf<ServiceEvent>(CompletionsRecovered(startedAt, completed = 0, abandoned = 1)), service.recoverCompletions())
        coVerifyCalled { inventory.finishStep(reservationId, startedAt) }
        coVerifyCalled(times = 0) { inventory.unpin(any()) }
        assertEquals(listOf<CheckoutEvent>(abandonedEvent()), checkoutSaves)
    }

    @Test
    fun `recovery reports a checkout whose stock can't be unpinned as a failure`() = runBlocking {
        coEvery { checkoutRepository.findCompleting(since = recoveryCutoff) } returns listOf(completing)
        val refused = ReservationNotFound(reservationId)
        coEvery { inventory.unpin(reservationId) } returns Err(refused)

        val failed = assertIs<CompletionRecoveryFailed>(service.recoverCompletions().single())

        assertEquals("Could not unpin $reservationId for unpaid checkout $checkoutId: $refused", failed.cause.message)
    }

    @Test
    fun `recovery reports a checkout that isn't being paid for as a failure`() = runBlocking {
        // An active checkout, which finding the completing ones never gives
        coEvery { checkoutRepository.findCompleting(since = recoveryCutoff) } returns listOf(started)

        val failed = assertIs<CompletionRecoveryFailed>(service.recoverCompletions().single())

        assertEquals("Checkout $checkoutId isn't being paid for", failed.cause.message)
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
    fun `expiring with nothing due reports nothing`() = runBlocking {
        time = afterExpiry
        coEvery { inventory.expireReservations(afterExpiry) } returns 0
        coEvery { checkoutRepository.findDue(afterExpiry, null, Page.SIZE) } returns Page(emptyList(), next = null)

        assertEquals(emptyList(), service.expireReservations())
        coVerifyCalled(times = 0) { serviceLog.recordEvent(any()) }
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun `expiring releases expired stock then ends every due checkout a page at a time and reports how many`() = runBlocking {
        time = afterExpiry
        val first = due()
        val second = due()
        val after = CheckoutCursor(first.expiresAt, first.id)
        coEvery { inventory.expireReservations(afterExpiry) } returns 2
        coEvery { checkoutRepository.findDue(afterExpiry, null, Page.SIZE) } returns Page(listOf(first), next = after)
        coEvery { checkoutRepository.findDue(afterExpiry, after, Page.SIZE) } returns Page(listOf(second), next = null)

        assertEquals(listOf<ServiceEvent>(CheckoutsExpired(afterExpiry, 2)), service.expireReservations())
        assertEquals(listOf<CheckoutEvent>(first.expire(afterExpiry).unwrap(), second.expire(afterExpiry).unwrap()), checkoutSaves)
        coVerifyCalled { serviceLog.recordEvent(CheckoutsExpired(afterExpiry, 2)) }
    }

    @Test
    fun `a checkout another request changed first is passed over and not counted`() = runBlocking {
        time = afterExpiry
        val refused = due()
        val expiring = due()
        coEvery { inventory.expireReservations(afterExpiry) } returns 0
        coEvery { checkoutRepository.findDue(afterExpiry, null, Page.SIZE) } returns Page(listOf(refused, expiring), next = null)
        coEvery { checkoutRepository.save(refused.expire(afterExpiry).unwrap()) } returns Err(CheckoutVersionConflict(refused.id, 1, 1))

        assertEquals(listOf<ServiceEvent>(CheckoutsExpired(afterExpiry, 1)), service.expireReservations())
        assertEquals(listOf<CheckoutEvent>(expiring.expire(afterExpiry).unwrap()), checkoutSaves)
    }

    @Test
    fun `expiring reports a failure as an error rather than throwing`() = runBlocking {
        val cause = IllegalStateException("Failed")
        coEvery { inventory.expireReservations(startedAt) } throws cause

        assertEquals(listOf<ServiceEvent>(CheckoutExpiryFailed(startedAt, cause)), service.expireReservations())
        coVerifyCalled { serviceLog.recordError(CheckoutExpiryFailed(startedAt, cause)) }
        coVerifyCalled(times = 0) { serviceLog.recordEvent(any()) }
    }

    @Test
    fun `expiring lets cancellation through`() = runBlocking {
        coEvery { inventory.expireReservations(startedAt) } throws CancellationException("Cancelled")

        val _ = assertFailsWith<CancellationException> { service.expireReservations() }
    }

    @Test
    fun `start ends a stranded checkout whose cart changed as it was held and starts a new one`() = runBlocking {
        val _ = stored(started)
        // Long enough after the reservation was asked for that the request that started it has stopped
        time = startedAt + 2.minutes
        // Version 3, changed by another request as this one held the cart, so not held
        val changed = cart.applyEvent(cart.addItem(ProductId.random(), 0, 1, startedAt).unwrap())
        coEvery { cartRepository.findCart(cartId) } returnsMany listOf(cart, cart, changed)
        coEvery { cartRepository.save(cart.startCheckout(checkoutId, time).unwrap()) } returns
            Err(CartVersionConflict(cartId, 3, 2))
        coEvery { inventory.release(reservationId, time) } returns Ok(reservation)
        val next = CheckoutId.random()
        every { checkoutRepository.newId(cartId) } returns next
        val nextRequest = request.copy(expiresAt = time + holdDuration)
        coEvery { inventory.reserve(nextRequest, time) } returns Ok(reservationFor(nextRequest))

        assertEquals(next, service.start(shopperId).unwrap().checkout.id)
        assertEquals(started.endForCartChange(time).unwrap(), checkoutSaves.first())
        coVerifyCalled { inventory.release(reservationId, time) }
    }

    @Test
    fun `start reports a cart that changed as it was let go by its cancelled checkout`() = runBlocking {
        val _ = stored(started.cancelled())
        // Still held, since the request that cancelled the checkout stopped before letting it go
        coEvery { cartRepository.findCart(cartId) } returns held
        val conflict = CartVersionConflict(cartId, 4, 3)
        coEvery { cartRepository.save(checkNotNull(held.heldBy(checkoutId)).endCheckout(startedAt)) } returns Err(conflict)

        assertEquals(CartRefused(conflict), service.start(shopperId).getError())
        coVerifyCalled { inventory.release(reservationId, startedAt) }
        coVerifyCalled(times = 0) { inventory.reserve(any(), any()) }
    }

    @Test
    fun `complete after expiry leaves the stock to the request that expired it first`() = runBlocking {
        val _ = stored(started)
        time = afterExpiry
        coEvery { checkoutRepository.save(started.expire(afterExpiry).unwrap()) } returns
            Err(CheckoutVersionConflict(checkoutId, 0, 1))

        assertEquals(CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.EXPIRED))), service.complete(shopperId, checkoutId, card).getError())
        coVerifyCalled(times = 0) { inventory.release(any(), any()) }
    }

    @Test
    fun `recovery waits while the processor can't say what it holds`() = runBlocking {
        coEvery { checkoutRepository.findCompleting(since = recoveryCutoff) } returns listOf(completing)
        coEvery { paymentProcessor.findAuthorizations(checkoutId.toString()) } returns Err(PaymentUnavailable)

        assertEquals(emptyList(), service.recoverCompletions())
        coVerifyCalled(times = 0) { inventory.unpin(any()) }
        coVerifyCalled(times = 0) { checkoutRepository.save(any()) }
    }
}
