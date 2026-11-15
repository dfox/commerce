package io.dfox.commerce.service.sales.checkout

import io.dfox.commerce.infrastructure.messaging.runUntilSettled
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.deadLetterRepository
import io.dfox.commerce.infrastructure.reservationRepository
import io.dfox.commerce.infrastructure.inventoryRepository
import io.dfox.commerce.infrastructure.cartRepository
import io.dfox.commerce.infrastructure.attributeRepository
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.catalog.attribute.EventSourcedAttributeRepository
import io.dfox.commerce.infrastructure.catalog.search.CaughtUpProductSearch
import io.dfox.commerce.domain.payments.PaymentFailed
import com.github.michaelbull.result.andThen
import io.dfox.commerce.infrastructure.payments.sent
import io.dfox.commerce.infrastructure.payments.webhooks
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.infrastructure.messaging.Messaging
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.service.inventory.InventoryService
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import com.github.michaelbull.result.Ok
import io.dfox.commerce.domain.sales.checkout.*
import io.dfox.commerce.infrastructure.sales.checkout.EventSourcedCheckoutRepository
import io.dfox.commerce.domain.payments.InvalidPaymentMethod as ProcessorInvalidPaymentMethod
import io.dfox.commerce.domain.inventory.ReservationNotFound
import io.dfox.commerce.domain.inventory.ReservationClosed
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.domain.sales.cart.CartNotFound
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.infrastructure.payments.succeedingCard
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.domain.catalog.product.toInput
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.*
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartCheckedOut
import io.dfox.commerce.domain.sales.cart.CartCheckoutEnded
import io.dfox.commerce.domain.sales.cart.CartCheckoutStarted
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.cart.CartItemAdded
import io.dfox.commerce.domain.sales.cart.CartItemQuantityUpdated
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.sales.cart.CartRepositoryError
import io.dfox.commerce.infrastructure.sales.cart.EventSourcedCartRepository
import io.dfox.commerce.infrastructure.inventory.testInventory
import io.dfox.commerce.infrastructure.sales.order.EventSourcedOrderRepository
import io.dfox.commerce.infrastructure.catalog.product.EventSourcedProductRepository
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.catalog.product.changePrice
import io.dfox.commerce.domain.catalog.product.saveNew
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.payments.PaymentUnavailable as ProcessorPaymentUnavailable
import com.github.michaelbull.result.Err
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentDeclined as ProcessorPaymentDeclined
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.service.sales.cart.CartServiceError
import io.dfox.commerce.domain.Page
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.messaging.storeIn
import io.dfox.commerce.infrastructure.messaging.salesTranslator
import io.dfox.commerce.infrastructure.inventory.EventSourcedInventoryRepository
import io.dfox.commerce.infrastructure.inventory.EventSourcedReservationRepository
import io.dfox.commerce.domain.inventory.ReservationRepository
import io.dfox.commerce.domain.inventory.ReservationEvent
import io.dfox.commerce.domain.inventory.ReservationRepositoryError
import io.dfox.commerce.domain.inventory.ReservationRequested

import io.dfox.commerce.service.ServiceEvent

import io.dfox.commerce.domain.payments.PaymentUnavailable

class CheckoutServiceTest {

    private val servers = TestServers(partitions = 1)

    @AfterTest
    fun closeServers() = servers.close()

    private val cartId = CartId.random()
    private val productA = ProductId.random()
    private val productB = ProductId.random()
    private val holdDuration = 10.minutes
    private val startedAt = Instant.parse("2026-01-01T12:00:00Z")
    private val afterExpiry = startedAt + holdDuration + 1.minutes
    private var time = startedAt

    private val productsLog = servers.log(TopicSpecs.products)
    private val productRepository = EventSourcedProductRepository(storeIn(productsLog), servers.store)
    private val productSearch = CaughtUpProductSearch(productsLog, productRepository, servers.searchIndex(IndexedProductSearch.SORTS))
    private val items = servers.inventoryRepository()
    private val reservations = servers.reservationRepository()
    private val inventory = servers.testInventory(items, reservations) { time }
    private val salesLog = servers.log(TopicSpecs.sales)
    private val checkoutEvents = servers.log(TopicSpecs.checkouts)
    private val checkoutRepository = EventSourcedCheckoutRepository(storeIn(checkoutEvents), servers.store)
    private val serviceLog = RecordingServiceLog()
    private val salesFromCheckouts =
        salesTranslator("sales-from-checkouts", checkoutEvents, salesLog, CheckoutEvent.Companion::integrationEventFor)

    /** How inventory sells paid-for stock: it hears of each paid checkout through sales' log */
    private val inventoryReactions = Messaging(
        subscriptions = listOf(
            salesFromCheckouts,
            Subscription("inventory-from-sales", salesLog, serviceLog) { event ->
                InventoryService(inventory, serviceLog) { time }.handle(event)
            }
        ),
        deadLetters = servers.deadLetterRepository()
    )
    private val orderEvents = servers.log(TopicSpecs.orders)
    private val orderRepository = EventSourcedOrderRepository(storeIn(orderEvents), servers.store)
    private val webhooks = servers.webhooks()
    private val paymentProcessor = FakePaymentProcessor(storeIn(webhooks), servers.store)
    private val cartRepository = InterleavingCartRepository(servers.cartRepository())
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

    // Version 2, holding 2 of productA and 3 of productB, with 5 of each in stock
    private suspend fun saveCart() {
        cartRepository.save(Cart.create(cartId, time)).unwrap()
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
        val item = assertNotNull(inventory.findItem(productId))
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

    /** Changes the cart just before the next save, as another request could */
    private fun changeCartBeforeNextSave() {
        cartRepository.beforeNextSave = {
            val cart = assertNotNull(cartRepository.findCart(cartId))
            cartRepository.save(cart.updateQuantity(productA, 1, time).unwrap()).unwrap()
        }
    }

    private suspend fun status(id: CheckoutId) = checkoutRepository.findById(id)?.status

    /** The cart changed after the service read it, which the version check found */
    private fun assertCartChanged(error: CheckoutServiceError?) {
        val refused = assertIs<CartRefused>(error)
        assertEquals(cartId, assertIs<CartVersionConflict>(refused.error).cartId)
    }

    @Test
    fun testStartHoldsStockForEverythingInTheCart() = runBlocking {
        saveCart()

        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(cartId, checkout.cartId)
        assertEquals(2, checkout.cartVersion)
        assertEquals(CheckoutStatus.Active, checkout.status)
        assertEquals(startedAt + holdDuration, checkout.expiresAt)
        assertEquals(
            listOf(CheckoutLine(productA, 2, Money.usd(1000).unwrap()), CheckoutLine(productB, 3, Money.usd(1000).unwrap())),
            checkout.lines
        )
        assertStock(productA, 5, 2)
        assertStock(productB, 5, 3)
    }

    private suspend fun changePrice(id: ProductId, price: Money) {
        productRepository.changePrice(id, price.amount.movePointRight(2).longValueExact())
    }

    @Test
    fun testStartFixesTheCurrentPrices() = runBlocking {
        saveCart()
        changePrice(productA, Money.usd(1500).unwrap())

        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(
            listOf(Money.usd(1500).unwrap(), Money.usd(1000).unwrap()),
            checkout.lines.map { it.unitPrice }
        )
        assertEquals(Money.usd(6000).unwrap(), checkout.total)
    }

    @Test
    fun testPriceChangeDoesNotAffectACheckoutThatHasStarted() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout

        changePrice(productA, Money.usd(9999).unwrap())

        assertEquals(checkout, service.start(cartId).unwrap().checkout)
        val completed = service.complete(checkout.id, succeedingCard).unwrap().checkout
        assertEquals(checkout.lines, completed.lines)
        assertEquals(Money.usd(5000).unwrap(), completed.total)
        assertEquals(Money.usd(5000).unwrap(), service.complete(checkout.id, succeedingCard).unwrap().checkout.total)
    }

    @Test
    fun testNewCheckoutAfterCancelUsesTheNewPrices() = runBlocking {
        saveCart()
        val first = service.start(cartId).unwrap().checkout
        val _ = service.cancel(first.id).unwrap().checkout

        changePrice(productA, Money.usd(2000).unwrap())

        assertEquals(Money.usd(7000).unwrap(), service.start(cartId).unwrap().checkout.total)
    }

    @Test
    fun testStartThatLosesARaceReturnsTheWinnersPrices() = runBlocking {
        saveCart()
        val racingService = serviceRacing(winnerRecorded = true)

        assertEquals(Money.usd(1400).unwrap(), racingService.start(cartId).unwrap().checkout.total)
    }

    @Test
    fun testStartThatLosesARaceBeforeTheWinnerRecordsItsCheckoutAsksToTryAgain() = runBlocking {
        saveCart()
        val racingService = serviceRacing(winnerRecorded = false)

        assertEquals(CheckoutStarting(cartId), racingService.start(cartId).getError())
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
    fun testAStartThatStoppedBeforeRecordingItsCheckoutIsReplacedOnTheNextStart() = runBlocking {
        saveCart()
        val stranded = strandedReservation()
        time += 2.minutes

        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(CheckoutStatus.Active, checkout.status)
        assertEquals(ReservationStatus.Released(ReleaseReason.REQUESTED), inventory.findReservation(stranded.id)?.status)
        // Only the new checkout holds the cart's stock
        assertStock(productA, 5, 2)
    }

    @Test
    fun testAReservationWithoutACheckoutIsLeftWhileItsStartMayStillBeRecordingIt() = runBlocking {
        saveCart()
        val reserving = strandedReservation()
        time += 10.seconds

        assertEquals(CheckoutStarting(cartId), service.start(cartId).getError())
        assertEquals(ReservationStatus.Active, inventory.findReservation(reserving.id)?.status)
    }

    /** A checkout for the cart, as if a start recorded it and then stopped before holding the cart */
    private suspend fun strandedCheckout(): CheckoutId {
        cartRepository.beforeNextSave = { throw IllegalStateException("The request stopped") }
        val _ = assertFailsWith<IllegalStateException> { service.start(cartId) }
        val checkout = assertNotNull(checkoutRepository.findOpen(cartId))
        assertNull(cartRepository.findCart(cartId)?.checkoutId)
        return checkout.id
    }

    @Test
    fun testACheckoutLeftWithoutHoldingItsCartHoldsItOnTheNextStart() = runBlocking {
        saveCart()
        val stranded = strandedCheckout()
        time += 2.minutes

        assertEquals(stranded, service.start(cartId).unwrap().checkout.id)
        assertEquals(stranded, cartRepository.findCart(cartId)?.checkoutId)
        assertStock(productA, 5, 2)
    }

    @Test
    fun testACheckoutLeftWithoutHoldingItsCartEndsIfTheCartChangedAndTheNextStartReplacesIt() = runBlocking {
        saveCart()
        val stranded = strandedCheckout()
        val cart = assertNotNull(cartRepository.findCart(cartId))
        cartRepository.save(cart.updateQuantity(productA, 1, time).unwrap()).unwrap()
        time += 2.minutes

        val checkout = service.start(cartId).unwrap().checkout

        assertNotEquals(stranded, checkout.id)
        assertEquals(listOf(CheckoutLine(productA, 1, Money.usd(1000).unwrap()), CheckoutLine(productB, 3, Money.usd(1000).unwrap())), checkout.lines)
        assertEquals(CheckoutStatus.Ended(EndReason.CART_CHANGED), status(stranded))
        assertEquals(checkout.id, cartRepository.findCart(cartId)?.checkoutId)
        // Only the new checkout holds the cart's stock
        assertStock(productA, 5, 1)
    }

    @Test
    fun testACheckoutLeftWithoutHoldingItsCartCantBePaidForOnceTheCartChanged() = runBlocking {
        saveCart()
        val stranded = strandedCheckout()
        val cart = assertNotNull(cartRepository.findCart(cartId))
        cartRepository.save(cart.updateQuantity(productA, 1, time).unwrap()).unwrap()
        time += 2.minutes

        assertEquals(
            CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.CART_CHANGED))),
            service.complete(stranded, succeedingCard).getError()
        )
        assertEquals(emptyList(), orderRepository.findPage(after = null, Page.SIZE).items)
        assertStock(productA, 5, 0)
    }

    @Test
    fun testACheckoutWithoutItsCartIsntPaidForWhileItsStartMayStillBeHoldingIt() = runBlocking {
        saveCart()
        val stranded = strandedCheckout()
        time += 10.seconds

        assertEquals(CheckoutStarting(cartId), service.complete(stranded, succeedingCard).getError())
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
            productRepository,
            inventory = servers.testInventory(items, racing) { time },
            checkoutRepository,
            orderRepository,
            paymentProcessor,
            holdDuration,
            serviceLog = serviceLog
        ) { time }
    }

    @Test
    fun testCompletePlacesAnOrderOnceAtItsFixedPrices() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        changePrice(productA, Money.usd(9999).unwrap())

        val _ = service.complete(checkout.id, succeedingCard).unwrap().checkout
        val _ = service.complete(checkout.id, succeedingCard).unwrap().checkout

        val order = orderRepository.findPage(after = null, Page.SIZE).items.single()
        assertEquals(checkout.id.value, order.id.value)
        assertEquals(cartId, order.cartId)
        assertEquals(startedAt, order.placedAt)
        assertEquals(Money.usd(5000).unwrap(), order.total)
        assertEquals(1, orderEvents.events().size)
    }

    @Test
    fun testOrderKeepsTheProductDetailsItWasPlacedWith() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        val _ = service.complete(checkout.id, succeedingCard).unwrap().checkout
        val product = assertNotNull(productRepository.findById(productA))

        val renamed = product.update(
            texts = ProductTranslations.default("Renamed", "New").unwrap().toInput(),
            attributes = product.attributes.toInput(),
            price = cents(1),
            updatedAt = time
        ).unwrap()
        productRepository.save(assertNotNull(renamed)).unwrap()

        val line = orderRepository.findPage(after = null, Page.SIZE).items.single().lines.single { it.productId == productA }
        assertEquals("Product A", line.translations.defaultText().name)
        assertEquals(product.sku, line.sku)
        assertEquals(2, line.quantity)
        assertEquals(Money.usd(1000).unwrap(), line.unitPrice)
        assertEquals(Money.usd(2000).unwrap(), line.lineTotal)
    }

    /** The service, as if [gone] had gone from the catalog */
    private fun serviceWithout(gone: Set<ProductId>) = CheckoutService(
        cartRepository,
        productRepository = object : ProductRepository by productRepository {
            override suspend fun findByIds(ids: Set<ProductId>) = productRepository.findByIds(ids - gone)
        },
        inventory,
        checkoutRepository,
        orderRepository,
        paymentProcessor,
        holdDuration,
        serviceLog = serviceLog
    ) { time }

    @Test
    fun testStartReportsEveryMissingProductWithoutReserving() = runBlocking {
        saveCart()

        assertEquals(
            ProductsNotFound(cartId, setOf(productA, productB)),
            serviceWithout(setOf(productA, productB)).start(cartId).getError()
        )

        assertStock(productA, 5, 0)
        assertStock(productB, 5, 0)
        assertNull(cartRepository.findCart(cartId)?.checkoutId)
        assertNull(service.findActive(cartId).unwrap())
    }

    @Test
    fun testStartReportsOnlyTheProductsThatAreMissing() = runBlocking {
        saveCart()

        assertEquals(ProductsNotFound(cartId, setOf(productB)), serviceWithout(setOf(productB)).start(cartId).getError())
    }

    @Test
    fun testCompleteReportsEveryMissingProductWithoutTakingMoney() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(
            ProductsNotFound(cartId, setOf(productA, productB)),
            serviceWithout(setOf(productA, productB)).complete(checkout.id, succeedingCard).getError()
        )

        assertEquals(CheckoutStatus.Active, status(checkout.id))
        assertStock(productA, 5, 2)
        assertStock(productB, 5, 3)
        assertEquals(checkout.id, cartRepository.findCart(cartId)?.checkoutId)
        assertCartUntouched()
        assertEquals(emptyList(), paymentEvents())
        assertEquals(emptyList(), orderRepository.findPage(after = null, Page.SIZE).items)
        // Nothing changed, so the checkout can still complete once its products can be found
        assertEquals(CheckoutStatus.Completed, service.complete(checkout.id, succeedingCard).unwrap().checkout.status)
    }

    @Test
    fun testCompleteReportsOnlyTheProductsThatAreMissing() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(
            ProductsNotFound(cartId, setOf(productB)),
            serviceWithout(setOf(productB)).complete(checkout.id, succeedingCard).getError()
        )
    }

    @Test
    fun testCheckoutsThatDoNotCompletePlaceNoOrder() = runBlocking {
        saveCart()
        val cancelled = service.start(cartId).unwrap().checkout
        val _ = service.cancel(cancelled.id).unwrap().checkout
        val _ = service.complete(cancelled.id, succeedingCard).getError()

        changeCartBeforeNextSave()
        assertCartChanged(service.start(cartId).getError())

        assertEquals(emptyList(), orderRepository.findPage(after = null, Page.SIZE).items)
        assertEquals(emptyList(), orderEvents.events())
    }

    @Test
    fun testStartReturnsTheActiveCheckout() = runBlocking {
        saveCart()
        val first = service.start(cartId).unwrap().checkout

        assertEquals(first, service.start(cartId).unwrap().checkout)

        assertStock(productA, 5, 2)
    }

    @Test
    fun testStartReportsUnknownCart() = runBlocking {
        assertEquals(CartRefused(CartNotFound(cartId)), service.start(cartId).getError())
    }

    @Test
    fun testStartReportsEmptyCart() = runBlocking {
        cartRepository.save(Cart.create(cartId, time)).unwrap()

        assertEquals(CartEmpty(cartId), service.start(cartId).getError())
    }

    @Test
    fun testStartNamesShortItemsFromTheProductsItAlreadyFound() = runBlocking {
        saveCart()
        inventory.remove(productA, 4, time).unwrap()
        var lookups = 0
        val counting = CheckoutService(
            cartRepository,
            productRepository = object : ProductRepository by productRepository {
                override suspend fun findByIds(ids: Set<ProductId>): Map<ProductId, Product> {
                    lookups += 1
                    return productRepository.findByIds(ids)
                }
            },
            inventory,
            checkoutRepository,
            orderRepository,
            paymentProcessor,
            holdDuration,
            serviceLog = serviceLog
        ) { time }

        assertEquals(
            InsufficientStock(listOf(
                ProductShortage(
                    productId = productA,
                    translations = ProductTranslations.default("Product A", "A product").unwrap(),
                    requested = 2,
                    available = 1
                )
            )),
            counting.start(cartId).getError()
        )
        assertEquals(1, lookups)
    }

    @Test
    fun testStartNamesEveryShortItemAndHoldsNothing() = runBlocking {
        val productC = ProductId.random()
        cartRepository.save(Cart.create(cartId, time)).unwrap()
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
        cartRepository.save(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 3,
                createdAt = time,
                productId = productC,
                productVersion = 0,
                quantity = 1
            )
        ).unwrap()
        saveProduct(productA, "Product A", 1)
        saveProduct(productB, "Product B", 2)
        saveProduct(productC, "Product C", 1)

        assertEquals(
            InsufficientStock(
                listOf(
                    ProductShortage(
                        productId = productA,
                        translations = ProductTranslations.default("Product A", "A product").unwrap(),
                        requested = 2,
                        available = 1
                    ),
                    ProductShortage(
                        productId = productB,
                        translations = ProductTranslations.default("Product B", "A product").unwrap(),
                        requested = 3,
                        available = 2
                    )
                )
            ),
            service.start(cartId).getError()
        )
        assertStock(productA, 1, 0)
        assertStock(productB, 2, 0)
        assertStock(productC, 1, 0)
        assertNull(service.findActive(cartId).unwrap())
    }

    @Test
    fun testStartAfterExpiryHoldsStockAgain() = runBlocking {
        saveCart()
        val first = service.start(cartId).unwrap().checkout
        time = afterExpiry

        val second = service.start(cartId).unwrap().checkout

        assertNotEquals(first.id, second.id)
        assertEquals(afterExpiry + holdDuration, second.expiresAt)
        assertEquals(CheckoutStatus.Ended(EndReason.EXPIRED), status(first.id))
        assertStock(productA, 5, 2)
    }

    @Test
    fun testFindActive() = runBlocking {
        saveCart()

        assertNull(service.findActive(cartId).unwrap())

        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(checkout, service.findActive(cartId).unwrap()?.checkout)

        time = afterExpiry

        assertNull(service.findActive(cartId).unwrap())
    }

    @Test
    fun testFindActiveRefusesAnUnknownCart() = runBlocking {
        val unknown = CartId.random()

        assertEquals(CartRefused(CartNotFound(unknown)), service.findActive(unknown).getError())
    }

    @Test
    fun testCompleteBuysTheItemsAndEmptiesTheCart() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout

        val completed = service.complete(checkout.id, succeedingCard).unwrap().checkout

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
        assertNull(service.findActive(cartId).unwrap())
    }

    @Test
    fun testCompleteAgainReturnsSameResultWithoutChangingAnything() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        val completed = service.complete(checkout.id, succeedingCard).unwrap().checkout

        assertEquals(completed, service.complete(checkout.id, succeedingCard).unwrap().checkout)

        assertStock(productA, 3, 0)
        assertStock(productB, 2, 0)
        assertEquals(4, cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun testCartCanCheckOutAgainAfterCompleting() = runBlocking {
        saveCart()
        val _ = service.complete(service.start(cartId).unwrap().checkout.id, succeedingCard).unwrap().checkout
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

        val second = service.complete(service.start(cartId).unwrap().checkout.id, succeedingCard).unwrap().checkout

        assertEquals(5, second.cartVersion)
        assertStock(productA, 2, 0)
        assertEquals(0, cartRepository.findCart(cartId)?.size())
    }

    @Test
    fun testCompleteReportsUnknownCheckout() = runBlocking {
        val id = CheckoutId.random()

        assertEquals(CheckoutRefused(CheckoutNotFound(id)), service.complete(id, succeedingCard).getError())
    }

    @Test
    fun testCompleteAfterExpiryFailsAndReturnsTheStock() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        time = afterExpiry

        assertEquals(
            CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.EXPIRED))),
            service.complete(checkout.id, succeedingCard).getError()
        )
        assertStock(productA, 5, 0)
        assertStock(productB, 5, 0)
        assertCartUntouched()
    }

    /** Changes the cart as another request would, with its own clock */
    private fun cartService(checkouts: CheckoutRepository = checkoutRepository, at: Instant) =
        CartService(cartRepository, productRepository, servers.attributeRepository(), productSearch, inventory, checkouts, serviceLog) { at }

    @Test
    fun testCompleteFailsAfterACartChangeLetGoOfTheExpiredCheckout() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        val _ = cartService(at = checkout.expiresAt).changeItemQuantity(cartId, productA, 1).unwrap()

        // As if completing read the clock just before expiry, then waited for the lock
        time = checkout.expiresAt - 1.milliseconds

        assertEquals(
            CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.EXPIRED))),
            service.complete(checkout.id, succeedingCard).getError()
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
    fun testACartChangeKeepsTheHoldIfCompletingBeganFirst() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        // As if paying began just before the expiry was recorded, having read the clock before expiry
        val checkouts = InterleavingCheckoutRepository(checkoutRepository)
        checkouts.beforeNextSave = {
            val latest = assertNotNull(checkoutRepository.findById(checkout.id))
            checkoutRepository.save(latest.beginCompletion(checkout.expiresAt - 1.milliseconds).unwrap()).unwrap()
        }

        assertEquals(
            CartServiceError.CartRefused(io.dfox.commerce.domain.sales.cart.CheckoutInProgress(checkout.id)),
            cartService(checkouts, checkout.expiresAt).changeItemQuantity(cartId, productA, 1).getError()
        )
        assertEquals(checkout.id, cartRepository.findCart(cartId)?.checkoutId)
        assertCartUntouched()
        assertEquals(CheckoutStatus.Completing, status(checkout.id))
    }

    @Test
    fun testCompleteGoesAheadIfAnotherRequestBeganAndAbandonedPayingAfterItReadTheCheckout() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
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
            productRepository,
            inventory,
            checkouts,
            orderRepository,
            paymentProcessor,
            holdDuration,
            serviceLog = serviceLog
        ) { time }

        assertEquals(CheckoutStatus.Completed, service.complete(checkout.id, succeedingCard).unwrap().checkout.status)
    }

    @Test
    fun testCompleteAfterCancelFails() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        val _ = service.cancel(checkout.id).unwrap().checkout

        assertEquals(
            CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.CANCELLED))),
            service.complete(checkout.id, succeedingCard).getError()
        )
        assertCartUntouched()
    }

    @Test
    fun testStartReleasesTheStockWhenTheCartChangesBeforeItIsHeld() = runBlocking {
        saveCart()
        changeCartBeforeNextSave()

        assertCartChanged(service.start(cartId).getError())

        assertNull(service.findActive(cartId).unwrap())
        assertStock(productA, 5, 0)
        assertStock(productB, 5, 0)

        val cart = assertNotNull(cartRepository.findCart(cartId))
        assertEquals(3, cart.version)
        assertEquals(1, cart.findItemByProductId(productA)?.quantity)
        assertNull(cart.checkoutId)

        // Nothing holds the cart, so it can start again, from the changed cart
        val retried = service.start(cartId).unwrap().checkout
        assertEquals(3, retried.cartVersion)
        assertEquals(retried.id, cartRepository.findCart(cartId)?.checkoutId)
    }

    @Test
    fun testStartHoldsTheCartSoThatItCannotChange() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout

        val cart = assertNotNull(cartRepository.findCart(cartId))
        assertEquals(checkout.id, cart.checkoutId)
        assertEquals(
            io.dfox.commerce.domain.sales.cart.CheckoutInProgress(checkout.id),
            cart.updateQuantity(productA, 1, time).getError()
        )
    }

    @Test
    fun testCancelLetsTheCartChangeAgain() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout

        val _ = service.cancel(checkout.id).unwrap().checkout
        val _ = service.cancel(checkout.id).unwrap().checkout

        val cart = assertNotNull(cartRepository.findCart(cartId))
        assertNull(cart.checkoutId)
        assertEquals(4, cart.version)
    }

    @Test
    fun testAnExpiredCheckoutStopsHoldingTheCartWhenANewOneStarts() = runBlocking {
        saveCart()
        val expired = service.start(cartId).unwrap().checkout
        time = afterExpiry

        val next = service.start(cartId).unwrap().checkout

        assertNotEquals(expired.id, next.id)
        assertEquals(next.id, cartRepository.findCart(cartId)?.checkoutId)
        assertEquals(
            listOf<CartEvent>(
                CartCheckoutEnded(
                    id = cartId,
                    sequenceNumber = 4,
                    createdAt = afterExpiry,
                    checkoutId = expired.id
                ),
                CartCheckoutStarted(
                    id = cartId,
                    sequenceNumber = 5,
                    createdAt = afterExpiry,
                    checkoutId = next.id
                )
            ),
            cartRepository.findEvents(cartId, 4)
        )
    }

    @Test
    fun testCheckoutCannotBeCompletedCancelledOrExpiredWhileCompleting() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        val inProgress = CheckoutRefused(CheckoutCompleting(checkout.id))
        cartRepository.beforeNextSave = {
            assertEquals(inProgress, service.complete(checkout.id, succeedingCard).getError())
            assertEquals(inProgress, service.cancel(checkout.id).getError())
            assertEquals(0, inventory.expireReservations(afterExpiry))
            assertEquals(checkout.id, service.start(cartId).unwrap().checkout.id)
        }

        assertEquals(CheckoutStatus.Completed, service.complete(checkout.id, succeedingCard).unwrap().checkout.status)
        assertStock(productA, 3, 0)
    }

    @Test
    fun testCompleteFinishesEvenIfTheCallerIsCancelled() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        lateinit var caller: Job
        cartRepository.beforeNextSave = {
            caller.cancel()

            // Suspends, as a slow save would, so the cancellation lands while the save is under way
            yield()
        }

        caller = launch(start = CoroutineStart.LAZY) {
            val _ = service.complete(checkout.id, succeedingCard)
        }
        caller.join()

        assertEquals(true, caller.isCancelled)
        assertEquals(CheckoutStatus.Completed, status(checkout.id))
        assertStock(productA, 3, 0)
        assertEquals(0, cartRepository.findCart(cartId)?.size())
    }

    @Test
    fun testCancelReleasesTheStockAndAllowsANewCheckout() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout

        val cancelled = service.cancel(checkout.id).unwrap().checkout

        assertEquals(CheckoutStatus.Ended(EndReason.CANCELLED), cancelled.status)
        assertStock(productA, 5, 0)
        assertStock(productB, 5, 0)
        assertCartUntouched()
        assertNull(service.findActive(cartId).unwrap())
        assertNotEquals(checkout.id, service.start(cartId).unwrap().checkout.id)
    }

    @Test
    fun testCancelAgainReturnsSameResultWithoutChangingAnything() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        val cancelled = service.cancel(checkout.id).unwrap().checkout

        assertEquals(cancelled, service.cancel(checkout.id).unwrap().checkout)

        assertStock(productA, 5, 0)
    }

    @Test
    fun testCancelAfterExpiryRecordsThatItExpired() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        time = afterExpiry

        assertEquals(
            CheckoutStatus.Ended(EndReason.EXPIRED),
            service.cancel(checkout.id).unwrap().checkout.status
        )
        assertStock(productA, 5, 0)
    }

    @Test
    fun testCancelAfterTheSweepKeepsTheExpiredStatus() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        time = afterExpiry
        val _ = service.expireReservations()

        assertEquals(
            CheckoutStatus.Ended(EndReason.EXPIRED),
            service.cancel(checkout.id).unwrap().checkout.status
        )
    }

    @Test
    fun testCancelReportsUnknownCheckout() = runBlocking {
        val id = CheckoutId.random()

        assertEquals(CheckoutRefused(CheckoutNotFound(id)), service.cancel(id).getError())
    }

    @Test
    fun testCancelAfterCompleteFails() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        val _ = service.complete(checkout.id, succeedingCard).unwrap().checkout

        assertEquals(CheckoutRefused(CheckoutClosed(CheckoutStatus.Completed)), service.cancel(checkout.id).getError())
        assertStock(productA, 3, 0)
    }

    /** What the processor did, leaving out each call it refused */
    private suspend fun paymentEvents() = webhooks.sent().filterNot { it is PaymentFailed }

    @Test
    fun testCompleteHoldsThenTakesTheCheckoutsTotal() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout

        val _ = service.complete(checkout.id, succeedingCard).unwrap().checkout

        val (authorized, captured) = paymentEvents()
        assertIs<PaymentAuthorized>(authorized)
        assertIs<PaymentCaptured>(captured)
        assertEquals(Money.usd(5000).unwrap(), authorized.amount)
        assertEquals(Money.usd(5000).unwrap(), captured.amount)
        assertEquals(checkout.id.toString(), authorized.reference)
        assertEquals(checkout.id.toString(), captured.reference)
        assertEquals(FakePaymentProcessor.Status.CAPTURED, paymentProcessor.findStatus(authorized.authorizationId))
    }

    @Test
    fun testCompletingAgainTakesNoMoreMoney() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout

        val _ = service.complete(checkout.id, succeedingCard).unwrap().checkout
        val _ = service.complete(checkout.id, succeedingCard).unwrap().checkout

        assertEquals(1, paymentEvents().count { it is PaymentCaptured })
    }

    @Test
    fun testADeclinedCardLeavesTheCheckoutActiveForAnotherCard() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(
            PaymentRefused(ProcessorPaymentDeclined(DeclineReason.INSUFFICIENT_FUNDS)),
            service.complete(checkout.id, PaymentMethod("pm_card_chargeDeclinedInsufficientFunds")).getError()
        )

        assertEquals(CheckoutStatus.Active, status(checkout.id))
        assertStock(productA, 5, 2)
        assertCartUntouched()
        assertEquals(checkout.id, cartRepository.findCart(cartId)?.checkoutId)
        assertEquals(emptyList(), orderRepository.findPage(after = null, Page.SIZE).items)
        assertEquals(emptyList(), paymentEvents())
        val declined = webhooks.sent().filterIsInstance<PaymentFailed>().single()
        assertEquals(ProcessorPaymentDeclined(DeclineReason.INSUFFICIENT_FUNDS), declined.error)
        assertEquals(checkout.id.toString(), declined.reference)

        assertEquals(CheckoutStatus.Completed, service.complete(checkout.id, succeedingCard).unwrap().checkout.status)
    }

    @Test
    fun testAnUnknownCardIsInvalidAndLeavesTheCheckoutActive() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(
            PaymentRefused(ProcessorInvalidPaymentMethod("pm_card_unknown")),
            service.complete(checkout.id, PaymentMethod("pm_card_unknown")).getError()
        )
        assertEquals(CheckoutStatus.Active, status(checkout.id))
    }

    @Test
    fun testAnUnavailableProcessorLeavesTheCheckoutActive() = runBlocking {
        saveCart()
        val unavailable = object : PaymentProcessor by paymentProcessor {
            override suspend fun authorize(amount: Money, method: PaymentMethod, reference: String, idempotencyKey: String) =
                Err(ProcessorPaymentUnavailable)
        }
        val down = CheckoutService(
            cartRepository,
            productRepository,
            inventory,
            checkoutRepository,
            orderRepository,
            paymentProcessor = unavailable,
            holdDuration,
            serviceLog = serviceLog
        ) { time }
        val checkout = down.start(cartId).unwrap().checkout

        assertEquals(PaymentRefused(ProcessorPaymentUnavailable), down.complete(checkout.id, succeedingCard).getError())
        assertEquals(CheckoutStatus.Active, status(checkout.id))
        assertCartUntouched()
    }

    /** The service as it is, but paying through [processor] */
    private fun payingThrough(processor: PaymentProcessor) =
        CheckoutService(
            cartRepository,
            productRepository,
            inventory,
            checkoutRepository,
            orderRepository,
            processor,
            holdDuration,
            serviceLog = serviceLog
        ) { time }

    /** The authorization the processor sent a webhook for, which is the only one in these tests */
    private suspend fun authorizationId() = paymentEvents().filterIsInstance<PaymentAuthorized>().single().authorizationId

    @Test
    fun testACaptureThatFailsVoidsTheHoldAndLeavesTheCheckoutActive() = runBlocking {
        saveCart()
        val failing = object : PaymentProcessor by paymentProcessor {
            override suspend fun capture(authorizationId: String, idempotencyKey: String) = Err(ProcessorPaymentUnavailable)
        }
        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(PaymentRefused(ProcessorPaymentUnavailable), payingThrough(failing).complete(checkout.id, succeedingCard).getError())

        assertEquals(CheckoutStatus.Active, status(checkout.id))
        assertEquals(FakePaymentProcessor.Status.VOIDED, paymentProcessor.findStatus(authorizationId()))
        assertCartUntouched()
    }

    @Test
    fun testAnAuthorizationWhoseAnswerWasLostIsVoided() = runBlocking {
        saveCart()
        // It holds the money, but the answer never arrives
        val losing = object : PaymentProcessor by paymentProcessor {
            override suspend fun authorize(amount: Money, method: PaymentMethod, reference: String, idempotencyKey: String) =
                paymentProcessor.authorize(amount, method, reference, idempotencyKey).andThen { Err(ProcessorPaymentUnavailable) }
        }
        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(PaymentRefused(ProcessorPaymentUnavailable), payingThrough(losing).complete(checkout.id, succeedingCard).getError())

        assertEquals(CheckoutStatus.Active, status(checkout.id))
        assertEquals(FakePaymentProcessor.Status.VOIDED, paymentProcessor.findStatus(authorizationId()))
    }

    @Test
    fun testACaptureWhoseAnswerWasLostStillCompletesTheSale() = runBlocking {
        saveCart()
        // It takes the money, but the answer never arrives
        val losing = object : PaymentProcessor by paymentProcessor {
            override suspend fun capture(authorizationId: String, idempotencyKey: String) =
                paymentProcessor.capture(authorizationId, idempotencyKey).andThen { Err(ProcessorPaymentUnavailable) }
        }
        val checkout = service.start(cartId).unwrap().checkout

        val completed = payingThrough(losing).complete(checkout.id, succeedingCard).unwrap()

        assertEquals(CheckoutStatus.Completed, completed.checkout.status)
        assertEquals(checkout.id.value, orderRepository.findPage(after = null, Page.SIZE).items.single().id.value)
        assertEquals(1, paymentEvents().filterIsInstance<PaymentCaptured>().size)
    }

    @Test
    fun testAFailedPaymentTheProcessorCantExplainWaitsForRecoveryToReleaseItsHold() = runBlocking {
        saveCart()
        val down = object : PaymentProcessor by paymentProcessor {
            override suspend fun capture(authorizationId: String, idempotencyKey: String) = Err(ProcessorPaymentUnavailable)
            override suspend fun findCapture(reference: String) = Err(ProcessorPaymentUnavailable)
        }
        val checkout = service.start(cartId).unwrap().checkout

        assertEquals(PaymentRefused(ProcessorPaymentUnavailable), payingThrough(down).complete(checkout.id, succeedingCard).getError())
        // Its hold may still be on the card, so it isn't let go until the processor can say
        assertEquals(CheckoutStatus.Completing, status(checkout.id))

        time += 6.minutes
        assertEquals(listOf<ServiceEvent>(CompletionsRecovered(time, completed = 0, abandoned = 1)), service.recoverCompletions())

        assertEquals(CheckoutStatus.Active, status(checkout.id))
        assertEquals(FakePaymentProcessor.Status.VOIDED, paymentProcessor.findStatus(authorizationId()))
    }

    @Test
    fun testRecoveryWaitsWhileAHoldCantBeVoided() = runBlocking {
        val checkout = stoppedWhilePaying(paid = false)
        val _ = paymentProcessor.authorize(checkout.total, succeedingCard, checkout.id.toString(), "stopped:authorize").unwrap()
        time += 6.minutes
        val down = object : PaymentProcessor by paymentProcessor {
            override suspend fun void(authorizationId: String, idempotencyKey: String) = Err(ProcessorPaymentUnavailable)
        }

        assertEquals(emptyList(), payingThrough(down).recoverCompletions())
        assertEquals(CheckoutStatus.Completing, status(checkout.id))

        val _ = service.recoverCompletions()
        assertEquals(CheckoutStatus.Active, status(checkout.id))
        assertEquals(FakePaymentProcessor.Status.VOIDED, paymentProcessor.findStatus(authorizationId()))
    }

    /**
     * A checkout whose request began paying, pinned its stock, took the money if [paid], and then
     * stopped. If [pinnedProducts] is false, it stopped after recording the pin on the reservation
     * but before any product was pinned.
     */
    private suspend fun stoppedWhilePaying(paid: Boolean, pinnedProducts: Boolean = true): Checkout {
        saveCart()
        val checkout = assertNotNull(checkoutRepository.findById(service.start(cartId).unwrap().checkout.id))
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
    fun testRecoveryFinishesASaleWhoseRequestStoppedAfterTakingTheMoney() = runBlocking {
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

    private suspend fun paidCheckouts(): List<CheckoutPaid> {
        salesFromCheckouts.runUntilSettled()
        return salesLog.events().filterIsInstance<CheckoutPaid>()
    }

    @Test
    fun testTheCaptureWebhookFinishesASaleWhoseRequestStoppedAfterTakingTheMoneyWithoutWaitingForRecovery() = runBlocking {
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
    fun testTheRequestAndTheWebhookFinishingASaleAtOnceRecordItOnce() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        // The webhook is handled just as the request, having paid, is about to check out the cart
        cartRepository.beforeNextSave = { service.handle(captured()).unwrap() }

        val completed = service.complete(checkout.id, succeedingCard).unwrap()

        assertEquals(CheckoutStatus.Completed, completed.checkout.status)
        assertEquals(1, orders().size)
        assertEquals(1, paidCheckouts().size)
        assertEquals(null, cartRepository.findCart(cartId)?.checkoutId)
        assertStock(productA, 3, 0)
    }

    @Test
    fun testACaptureWebhookForACompletedCheckoutChangesNothing() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        val _ = service.complete(checkout.id, succeedingCard).unwrap()

        assertEquals(Ok(Unit), service.handle(captured()))

        assertEquals(1, orders().size)
        assertEquals(1, paidCheckouts().size)
    }

    @Test
    fun testMoneyTakenForACheckoutThatIsntBeingPaidForIsLeftForAPerson() = runBlocking {
        saveCart()
        val checkout = service.start(cartId).unwrap().checkout
        val authorization = paymentProcessor.authorize(
            checkout.total,
            succeedingCard,
            reference = checkout.id.toString(),
            idempotencyKey = "stray:authorize"
        ).unwrap()
        val _ = paymentProcessor.capture(authorization.id, "stray:capture").unwrap()
        val error = PaidCheckoutNotCompleting(checkout.id, CheckoutStatus.Active)

        assertEquals(Err(error), service.handle(captured()))

        assertEquals(CheckoutStatus.Active, status(checkout.id))
        assertEquals(emptyList(), orders())
        assertEquals(error, serviceLog.errors.last())
    }

    @Test
    fun testRecoveryFinishesPinningStockThatStoppedPartWayBeforeSellingIt() = runBlocking {
        val checkout = stoppedWhilePaying(paid = true, pinnedProducts = false)
        time += 6.minutes

        val _ = service.recoverCompletions()

        assertEquals(CheckoutStatus.Completed, status(checkout.id))
        assertStock(productA, 3, 0)
    }

    @Test
    fun testRecoveryReopensACheckoutWhoseRequestStoppedBeforePaying() = runBlocking {
        val checkout = stoppedWhilePaying(paid = false)
        time += 6.minutes

        assertEquals(listOf<ServiceEvent>(CompletionsRecovered(time, completed = 0, abandoned = 1)), service.recoverCompletions())

        assertEquals(CheckoutStatus.Active, status(checkout.id))
        assertEquals(ReservationStatus.Active, inventory.findReservation(checkout.reservationId)?.status)
        assertEquals(emptyList(), orderRepository.findPage(after = null, Page.SIZE).items)
        // It can be paid for as usual, before it expires
        assertEquals(CheckoutStatus.Completed, service.complete(checkout.id, succeedingCard).unwrap().checkout.status)
    }

    @Test
    fun testRecoveryLeavesACheckoutThatOnlyJustBeganPaying() = runBlocking {
        val checkout = stoppedWhilePaying(paid = true)
        time += 1.minutes

        assertEquals(emptyList(), service.recoverCompletions())

        assertEquals(CheckoutStatus.Completing, status(checkout.id))
    }

    @Test
    fun testRecoveryWaitsWhileTheProcessorCantSayWhetherItWasPaid() = runBlocking {
        val checkout = stoppedWhilePaying(paid = true)
        time += 6.minutes
        val unsure = object : PaymentProcessor by paymentProcessor {
            override suspend fun findCapture(reference: String) = Err(PaymentUnavailable)
        }
        val service = CheckoutService(
            cartRepository,
            productRepository,
            inventory,
            checkoutRepository,
            orderRepository,
            unsure,
            holdDuration,
            serviceLog = serviceLog
        ) { time }

        assertEquals(emptyList(), service.recoverCompletions())

        assertEquals(CheckoutStatus.Completing, status(checkout.id))
    }
}
