package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.checkoutRepository
import io.dfox.commerce.infrastructure.cartRepository
import io.dfox.commerce.infrastructure.attributeRepository
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.catalog.attribute.EventSourcedAttributeRepository
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.storeIn
import io.dfox.commerce.infrastructure.catalog.search.CaughtUpProductSearch
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.infrastructure.sales.checkout.EventSourcedCheckoutRepository
import io.dfox.commerce.domain.sales.cart.QuantityLimitExceeded
import io.dfox.commerce.domain.sales.cart.ItemNotInCart
import io.dfox.commerce.domain.sales.cart.InvalidQuantity
import io.dfox.commerce.domain.sales.cart.CheckoutInProgress
import io.dfox.commerce.domain.sales.cart.CartNotFound
import io.dfox.commerce.domain.sales.cart.ProductVersionNotNewer
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.ReservationId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.service.sales.cart.CartServiceError.*
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.cart.CartItemAdded
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.sales.cart.CartRepositoryError
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.infrastructure.sales.cart.EventSourcedCartRepository
import io.dfox.commerce.infrastructure.inventory.testInventory
import io.dfox.commerce.infrastructure.catalog.product.EventSourcedProductRepository
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.service.now
import io.dfox.commerce.domain.catalog.product.saveNew
import io.dfox.commerce.domain.catalog.product.changePrice
import io.dfox.commerce.domain.catalog.product.ProductChange.PriceChanged
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.cart.CartCursor
import io.dfox.commerce.service.ServiceEvent
import kotlin.test.assertIs
import io.dfox.commerce.domain.sales.cart.CartCheckoutEnded
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import io.dfox.commerce.service.ProductShortage

class CartServiceTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val cartId = CartId.random()
    private val productA = ProductId.random()
    private val productB = ProductId.random()
    private val cartRepository = servers.cartRepository()
    private val productsLog = servers.log(TopicSpecs.products)
    private val productRepository = EventSourcedProductRepository(storeIn(productsLog), servers.store)
    private val productSearch = CaughtUpProductSearch(productsLog, productRepository, servers.searchIndex(IndexedProductSearch.SORTS))
    private val inventory = servers.testInventory()
    private val checkoutRepository = servers.checkoutRepository()
    private val serviceLog = RecordingServiceLog()
    private val attributeRepository = servers.attributeRepository()
    private val service = CartService(cartRepository, productRepository, attributeRepository, productSearch, inventory, checkoutRepository, serviceLog)

    /** Rejects every save, as if another writer always got in after the service's read */
    private class ConflictingCartRepository(
        private val delegate: CartRepository
    ) : CartRepository by delegate {

        override suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError> =
            Err(CartVersionConflict(event.id, event.sequenceNumber, event.sequenceNumber))
    }

    // Version 1, holding 1 of productA, with 10 of productA and productB in stock
    private suspend fun saveCart() {
        cartRepository.save(Cart.create(cartId, now())).unwrap()
        cartRepository.save(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 1,
                createdAt = now(),
                productId = productA,
                productVersion = 0,
                quantity = 1
            )
        ).unwrap()
        saveProduct(productA, "Product A", 10)
        saveProduct(productB, "Product B", 10)
    }

    private suspend fun saveProduct(id: ProductId, name: String, stock: Int) {
        productRepository.saveNew(id, name)
        inventory.receive(id, stock, now()).unwrap()
    }

    /**
     * Starts a checkout of [quantity] of [productId] at $10.00, as the checkout service does: holds
     * the stock, records the checkout, and holds the cart. Returns the checkout's ID.
     */
    private suspend fun reserve(
        forCart: CartId,
        productId: ProductId,
        quantity: Int,
        expiresIn: Duration = 10.minutes
    ): CheckoutId {
        val reservation = ReservationRequest(
            id = ReservationId.random(),
            holder = forCart.toString(),
            lines = listOf(ReservationLine(productId, quantity)),
            expiresAt = now() + expiresIn
        )
        val reserved = inventory.reserve(reservation, now()).unwrap()
        val started = Checkout.create(
            CheckoutId.random(),
            cartId = forCart,
            cartVersion = 1,
            reservationId = reserved.id,
            lines = listOf(CheckoutLine(productId, quantity, Money.usd(1000).unwrap())),
            expiresAt = reserved.expiresAt,
            at = now()
        )
        checkoutRepository.save(started).unwrap()
        // So that the cart itself refuses changes
        cartRepository.findCart(forCart)?.let { cart ->
            cartRepository.save(cart.startCheckout(started.checkoutId, now()).unwrap()).unwrap()
        }
        return started.checkoutId
    }

    private suspend fun storedQuantity(productId: ProductId) =
        cartRepository.findCart(cartId)?.findItemByProductId(productId)?.quantity

    /** How many of each product are available, as the shop shows them */
    private suspend fun availability() =
        service.findProducts(SortLanguage.ENGLISH).items.associate { view -> view.product.id to view.available }

    /** What's changed about [productId] since the cart recorded its version */
    private suspend fun changesTo(productId: ProductId) =
        service.findCart(cartId).unwrap().items.single { it.product.id == productId }.changes

    @Test
    fun testFindProductsSubtractsReservedStock() = runBlocking {
        saveCart()
        val unstocked = ProductId.random()
        productRepository.saveNew(unstocked, "Unstocked")
        val _ = reserve(CartId.random(), productA, 4)

        assertEquals(mapOf(productA to 6, productB to 10, unstocked to 0), availability())
    }

    @Test
    fun testFindProductsFindsWhatTheQueryMatchesInOrderOfTheReadersNames() = runBlocking {
        saveCart()
        val apple = ProductId.random()
        productRepository.saveNew(apple, "Product apple", sku = "APPLE-1")

        val found = service.findProducts(SortLanguage.ENGLISH, ProductQuery.of("prod").unwrap()).items.map { it.product.id }

        // "Product A", then "Product apple", then "Product B"
        assertEquals(listOf(productA, apple, productB), found)
        assertEquals(listOf(apple), service.findProducts(SortLanguage.SPANISH, ProductQuery.of("apple").unwrap()).items.map { it.product.id })
    }

    @Test
    fun testFindProductsCountsExpiredStockWithoutReleasingIt() = runBlocking {
        saveCart()
        val _ = reserve(
            forCart = CartId.random(),
            productId = productA,
            quantity = 4,
            expiresIn = (-1).minutes
        )

        assertEquals(10, availability()[productA])
        assertEquals(4, inventory.findItem(productA)?.reserved)
    }

    @Test
    fun testAddItemDoesNotWaitForTheSweepToReleaseExpiredStock() = runBlocking {
        saveCart()
        val _ = reserve(
            forCart = CartId.random(),
            productId = productB,
            quantity = 10,
            expiresIn = (-1).minutes
        )

        assertEquals(3, service.addItem(cartId, productB, 3).unwrap().cart.findItemByProductId(productB)?.quantity)
        assertEquals(10, inventory.findItem(productB)?.reserved)
    }

    @Test
    fun testAddItemReportsUnknownProductWithoutStoring() = runBlocking {
        saveCart()
        val unknownProduct = ProductId.random()

        assertEquals(
            ProductNotFound(unknownProduct),
            service.addItem(cartId, unknownProduct, 1).getError()
        )
        assertEquals(1, cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun testAddItemReportsInsufficientStockWithoutStoring() = runBlocking {
        saveCart()

        assertEquals(
            InsufficientStock(listOf(
                ProductShortage(
                    productId = productB,
                    translations = ProductTranslations.default("Product B", "A product").unwrap(),
                    requested = 11,
                    available = 10
                )
            )),
            service.addItem(cartId, productB, 11).getError()
        )
        assertEquals(1, cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun testAddItemReportsProductWithNoStock() = runBlocking {
        saveCart()
        val unstocked = ProductId.random()
        productRepository.saveNew(unstocked, "Unstocked")

        assertEquals(
            InsufficientStock(listOf(
                ProductShortage(
                    productId = unstocked,
                    translations = ProductTranslations.default("Unstocked", "A product").unwrap(),
                    requested = 1,
                    available = 0
                )
            )),
            service.addItem(cartId, unstocked, 1).getError()
        )
    }

    @Test
    fun testAddItemCountsQuantityAlreadyInCart() = runBlocking {
        saveCart()

        assertEquals(
            InsufficientStock(listOf(
                ProductShortage(
                    productId = productA,
                    translations = ProductTranslations.default("Product A", "A product").unwrap(),
                    requested = 11,
                    available = 10
                )
            )),
            service.addItem(cartId, productA, 10).getError()
        )
        assertEquals(1, storedQuantity(productA))
    }

    @Test
    fun testAddItemAcceptsEverythingAvailable() = runBlocking {
        saveCart()
        val _ = reserve(CartId.random(), productB, 4)

        assertEquals(6, service.addItem(cartId, productB, 6).unwrap().cart.findItemByProductId(productB)?.quantity)
    }

    @Test
    fun testAddItemExcludesStockReservedByOtherCarts() = runBlocking {
        saveCart()
        val _ = reserve(CartId.random(), productB, 4)

        assertEquals(
            InsufficientStock(listOf(
                ProductShortage(
                    productId = productB,
                    translations = ProductTranslations.default("Product B", "A product").unwrap(),
                    requested = 7,
                    available = 6
                )
            )),
            service.addItem(cartId, productB, 7).getError()
        )
    }

    @Test
    fun testAddItemReportsUnknownProductBeforeInvalidQuantity() = runBlocking {
        saveCart()
        val unknownProduct = ProductId.random()

        // The cart needs the product's version to handle the command, so the product is found first
        assertEquals(
            ProductNotFound(unknownProduct),
            service.addItem(cartId, unknownProduct, 0).getError()
        )
        assertEquals(CartRefused(InvalidQuantity(0)), service.addItem(cartId, productB, 0).getError())
    }

    @Test
    fun testChangeItemQuantityReportsInsufficientStockOnIncrease() = runBlocking {
        saveCart()

        assertEquals(
            InsufficientStock(listOf(
                ProductShortage(
                    productId = productA,
                    translations = ProductTranslations.default("Product A", "A product").unwrap(),
                    requested = 11,
                    available = 10
                )
            )),
            service.changeItemQuantity(cartId, productA, 11).getError()
        )
        assertEquals(1, storedQuantity(productA))
    }

    @Test
    fun testOversubscribedCartCanDecreaseOrKeepQuantityButNotIncrease() = runBlocking {
        saveCart()
        assertEquals(2, service.changeItemQuantity(cartId, productA, 5).unwrap().cart.version)
        val _ = reserve(CartId.random(), productA, 8)

        assertEquals(
            InsufficientStock(listOf(
                ProductShortage(
                    productId = productA,
                    translations = ProductTranslations.default("Product A", "A product").unwrap(),
                    requested = 6,
                    available = 2
                )
            )),
            service.changeItemQuantity(cartId, productA, 6).getError()
        )
        assertEquals(5, service.changeItemQuantity(cartId, productA, 5).unwrap().cart.findItemByProductId(productA)?.quantity)
        assertEquals(3, service.changeItemQuantity(cartId, productA, 3).unwrap().cart.findItemByProductId(productA)?.quantity)
    }

    @Test
    fun testRemoveItemAllowedWithNoStockLeft() = runBlocking {
        saveCart()
        val _ = reserve(CartId.random(), productA, 10)

        assertNull(service.removeItem(cartId, productA).unwrap().cart.findItemByProductId(productA))
    }

    @Test
    fun testChangesRejectedDuringCheckout() = runBlocking {
        saveCart()
        val checkoutId = reserve(cartId, productA, 1)
        val expected = CartRefused(CheckoutInProgress(checkoutId))

        assertEquals(expected, service.addItem(cartId, productB, 1).getError())
        assertEquals(expected, service.changeItemQuantity(cartId, productA, 2).getError())
        assertEquals(expected, service.removeItem(cartId, productA).getError())
        // Version 2 is the checkout holding the cart
        assertEquals(2, cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun testCheckoutInProgressReportedBeforeOtherValidation() = runBlocking {
        saveCart()
        val checkoutId = reserve(cartId, productA, 1)

        assertEquals(CartRefused(CheckoutInProgress(checkoutId)), service.addItem(cartId, productB, 0).getError())
    }

    @Test
    fun testChangesAllowedOnceCheckoutHasEnded() = runBlocking {
        saveCart()
        val checkoutId = reserve(cartId, productA, 1)
        // As cancelling does, apart from letting the cart go
        val checkout = assertNotNull(checkoutRepository.findById(checkoutId))
        checkoutRepository.save(checkout.cancel(now()).unwrap()).unwrap()
        val _ = inventory.release(checkout.reservationId, now()).unwrap()

        // The cart hears that its checkout ended at version 3, then changes
        assertEquals(4, service.addItem(cartId, productB, 1).unwrap().cart.version)
    }

    @Test
    fun testChangesAllowedOnceCheckoutHasExpired() = runBlocking {
        saveCart()
        val checkoutId = reserve(
            forCart = cartId,
            productId = productA,
            quantity = 1,
            expiresIn = (-1).minutes
        )

        val changed = service.addItem(cartId, productB, 1).unwrap().cart

        assertEquals(4, changed.version)
        assertNull(changed.checkoutId)
        val ended = assertIs<CartCheckoutEnded>(cartRepository.findEvents(cartId, 3).first())
        assertEquals(checkoutId, ended.checkoutId)
    }

    @Test
    fun testOtherCartsCheckoutDoesNotBlockChanges() = runBlocking {
        saveCart()
        val _ = reserve(CartId.random(), productA, 1)

        assertEquals(2, service.addItem(cartId, productB, 1).unwrap().cart.version)
    }

    @Test
    fun testFindCartReturnsCart() = runBlocking {
        saveCart()

        val cart = service.findCart(cartId).unwrap().cart

        assertEquals(cartId, cart.id)
        assertEquals(1, cart.version)
    }

    @Test
    fun testACartViewHasEveryProductInTheCartWithItsTotals() = runBlocking {
        saveCart()
        val view = service.addItem(cartId, productB, 2).unwrap()

        assertEquals(listOf(productA, productB), view.items.map { it.product.id })
        assertEquals(listOf(Money.usd(1000).unwrap(), Money.usd(2000).unwrap()), view.items.map { it.lineTotal })
        assertEquals(Money.usd(3000).unwrap(), view.total)
    }

    @Test
    fun testAnEmptyCartTotalsZero() = runBlocking {
        saveCart()
        val view = service.removeItem(cartId, productA).unwrap()

        assertEquals(Money.zero(Money.USD), view.total)
    }

    @Test
    fun testFindCartReportsEveryProductThatIsMissing() = runBlocking {
        saveCart()
        val _ = service.addItem(cartId, productB, 1).unwrap()
        val missing = CartService(
            cartRepository,
            object : ProductRepository by productRepository {
                override suspend fun findByIds(ids: Set<ProductId>) = productRepository.findByIds(ids - setOf(productA, productB))
            },
            attributeRepository,
            productSearch,
            inventory,
            checkoutRepository,
            serviceLog
        )

        val error = ProductsNotFound(cartId, setOf(productA, productB))
        assertEquals(error, missing.findCart(cartId).getError())
        assertEquals(error, serviceLog.errors.last())
    }

    @Test
    fun testFindCartReportsUnknownCart() = runBlocking {
        assertEquals(
            CartRefused(CartNotFound(cartId)),
            service.findCart(cartId).getError()
        )
    }

    @Test
    fun testAddItemStoresNewItem() = runBlocking {
        saveCart()

        val cart = service.addItem(cartId, productB, 3).unwrap().cart

        assertEquals(2, cart.version)
        assertEquals(3, cart.findItemByProductId(productB)?.quantity)
        assertEquals(3, cartRepository.findCart(cartId)?.findItemByProductId(productB)?.quantity)
    }

    @Test
    fun testAddItemSumsQuantityOfExistingItem() = runBlocking {
        saveCart()

        val cart = service.addItem(cartId, productA, 3).unwrap().cart

        assertEquals(4, cart.findItemByProductId(productA)?.quantity)
        assertEquals(4, cartRepository.findCart(cartId)?.findItemByProductId(productA)?.quantity)
    }

    @Test
    fun testAddItemReportsUnknownCart() = runBlocking {
        assertEquals(
            CartRefused(CartNotFound(cartId)),
            service.addItem(cartId, productA, 1).getError()
        )
    }

    @Test
    fun testAddItemReportsInvalidQuantityWithoutStoring() = runBlocking {
        saveCart()

        assertEquals(
            CartRefused(InvalidQuantity(0)),
            service.addItem(cartId, productB, 0).getError()
        )
        assertEquals(1, cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun testAddItemReportsQuantityLimitExceeded() = runBlocking {
        saveCart()

        assertEquals(
            CartRefused(QuantityLimitExceeded(productA, 1, Cart.MAX_QUANTITY)),
            service.addItem(cartId, productA, Cart.MAX_QUANTITY).getError()
        )
        assertEquals(1, cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun testChangeItemQuantityStoresQuantity() = runBlocking {
        saveCart()

        val cart = service.changeItemQuantity(cartId, productA, 5).unwrap().cart

        assertEquals(2, cart.version)
        assertEquals(5, cart.findItemByProductId(productA)?.quantity)
        assertEquals(5, cartRepository.findCart(cartId)?.findItemByProductId(productA)?.quantity)
    }

    @Test
    fun testChangeItemQuantityReportsUnknownCart() = runBlocking {
        assertEquals(
            CartRefused(CartNotFound(cartId)),
            service.changeItemQuantity(cartId, productA, 5).getError()
        )
    }

    @Test
    fun testChangeItemQuantityReportsMissingItem() = runBlocking {
        saveCart()

        assertEquals(
            CartRefused(ItemNotInCart(productB)),
            service.changeItemQuantity(cartId, productB, 5).getError()
        )
    }

    @Test
    fun testChangeItemQuantityReportsInvalidQuantityWithoutStoring() = runBlocking {
        saveCart()

        assertEquals(
            CartRefused(InvalidQuantity(0)),
            service.changeItemQuantity(cartId, productA, 0).getError()
        )
        assertEquals(1, cartRepository.findCart(cartId)?.findItemByProductId(productA)?.quantity)
    }

    @Test
    fun testChangeItemQuantityReportsMissingItemBeforeInvalidQuantity() = runBlocking {
        saveCart()

        assertEquals(
            CartRefused(ItemNotInCart(productB)),
            service.changeItemQuantity(cartId, productB, 0).getError()
        )
    }

    @Test
    fun testRemoveItemStoresRemoval() = runBlocking {
        saveCart()

        val cart = service.removeItem(cartId, productA).unwrap().cart

        assertEquals(2, cart.version)
        assertNull(cart.findItemByProductId(productA))
        assertNull(cartRepository.findCart(cartId)?.findItemByProductId(productA))
    }

    @Test
    fun testRemoveItemReportsUnknownCart() = runBlocking {
        assertEquals(
            CartRefused(CartNotFound(cartId)),
            service.removeItem(cartId, productA).getError()
        )
    }

    @Test
    fun testRemoveItemReportsMissingItem() = runBlocking {
        saveCart()

        assertEquals(
            CartRefused(ItemNotInCart(productB)),
            service.removeItem(cartId, productB).getError()
        )
    }

    @Test
    fun testChangesReportCartChangedWhenSaveConflicts() = runBlocking {
        saveCart()
        val conflicted = CartService(
            ConflictingCartRepository(cartRepository),
            productRepository,
            attributeRepository,
            productSearch,
            inventory,
            checkoutRepository,
            serviceLog
        )
        val expected = CartRefused(CartVersionConflict(cartId, 2, 2))

        assertEquals(expected, conflicted.addItem(cartId, productB, 1).getError())
        assertEquals(expected, conflicted.changeItemQuantity(cartId, productA, 5).getError())
        assertEquals(expected, conflicted.removeItem(cartId, productA).getError())
    }

    @Test
    fun testFindCartReportsWhatChangedSinceEachWasAdded() = runBlocking {
        saveCart()
        val _ = service.addItem(cartId, productB, 1).unwrap()
        productRepository.changePrice(productA, 1500)

        assertEquals(listOf(PriceChanged(Money.usd(1000).unwrap(), Money.usd(1500).unwrap())), changesTo(productA))
        assertEquals(emptyList(), changesTo(productB))
    }

    @Test
    fun testFindCartIgnoresAPriceChangeAfterTheCheckoutFixedIt() = runBlocking {
        saveCart()
        // The reservation fixes productA at its price when added, $10.00
        val _ = reserve(cartId, productA, 1)
        productRepository.changePrice(productA, 1500)

        assertEquals(emptyList(), changesTo(productA))
    }

    @Test
    fun testFindCartMeasuresToCurrentPricesOnceTheCheckoutHasExpired() = runBlocking {
        saveCart()
        val _ = reserve(
            forCart = cartId,
            productId = productA,
            quantity = 1,
            expiresIn = 0.minutes
        )
        productRepository.changePrice(productA, 1500)

        assertEquals(listOf(PriceChanged(Money.usd(1000).unwrap(), Money.usd(1500).unwrap())), changesTo(productA))
    }

    @Test
    fun testAcknowledgingChangesStopsThemBeingShown() = runBlocking {
        saveCart()
        productRepository.changePrice(productA, 1500)

        val view = service.acknowledgeChanges(cartId, productA, 1).unwrap()

        assertEquals(1, view.cart.findItemByProductId(productA)?.productVersion)
        assertEquals(emptyList(), view.items.single { it.product.id == productA }.changes)
    }

    @Test
    fun testAChangeMadeAfterTheShopperSawTheProductIsStillShown() = runBlocking {
        saveCart()
        productRepository.changePrice(productA, 1500)
        // The shopper was shown version 1, and the product changes again before they acknowledge it
        productRepository.changePrice(productA, 2000)

        val _ = service.acknowledgeChanges(cartId, productA, 1).unwrap()

        assertEquals(listOf(PriceChanged(Money.usd(1500).unwrap(), Money.usd(2000).unwrap())), changesTo(productA))
    }

    @Test
    fun testAcknowledgingChangesRejectsAVersionTheProductHasNotReached() = runBlocking {
        saveCart()

        assertEquals(ProductVersionNotFound(productA, 1), service.acknowledgeChanges(cartId, productA, 1).getError())
        assertEquals(0, cartRepository.findCart(cartId)?.findItemByProductId(productA)?.productVersion)
    }

    @Test
    fun testAcknowledgingChangesTwiceIsRefusedByTheCart() = runBlocking {
        saveCart()
        productRepository.changePrice(productA, 1500)
        val _ = service.acknowledgeChanges(cartId, productA, 1).unwrap().cart

        assertEquals(
            CartRefused(ProductVersionNotNewer(productA, 1, 1)),
            service.acknowledgeChanges(cartId, productA, 1).getError()
        )
    }

    @Test
    fun testAcknowledgingChangesRejectsAnUnknownProduct() = runBlocking {
        saveCart()
        val unknown = ProductId.random()

        assertEquals(ProductNotFound(unknown), service.acknowledgeChanges(cartId, unknown, 1).getError())
    }

    private val createdAt = Instant.parse("2026-01-01T12:00:00Z")

    /** The cart service at [at], as the sweep would run it */
    private fun serviceAt(at: Instant, carts: CartRepository = cartRepository) =
        CartService(carts, productRepository, attributeRepository, productSearch, inventory, checkoutRepository, serviceLog, clock = { at })

    @Test
    fun testCreateCartMakesAnEmptyCartThatCanBeFoundAgain() = runBlocking {
        val created = serviceAt(createdAt).createCart().unwrap()

        assertEquals(emptyList(), created.items)
        assertEquals(created.cart.id, service.findCart(created.cart.id).unwrap().cart.id)
        assertNotEquals(created.cart.id, serviceAt(createdAt).createCart().unwrap().cart.id)
    }

    @Test
    fun testExpireCartsReapsCartsLeftLongEnoughAndKeepsTheRest() = runBlocking {
        val left = serviceAt(createdAt).createCart().unwrap().cart.id
        val recent = serviceAt(createdAt + 1.minutes).createCart().unwrap().cart.id
        val at = createdAt + Cart.EXPIRES_AFTER

        assertEquals(listOf<ServiceEvent>(CartsExpired(at, 1)), serviceAt(at).expireCarts())

        assertEquals(CartRefused(CartNotFound(left)), service.findCart(left).getError())
        assertNotNull(cartRepository.findCart(recent))
        assertEquals(listOf<CartServiceEvent>(CartsExpired(at, 1)), serviceLog.events)
    }

    @Test
    fun testExpireCartsKeepsACartHeldByACheckout() = runBlocking<Unit> {
        val held = serviceAt(createdAt).createCart().unwrap().cart.id
        val cart = assertNotNull(cartRepository.findCart(held))
        cartRepository.save(cart.startCheckout(CheckoutId.random(), createdAt).unwrap()).unwrap()

        assertEquals(emptyList(), serviceAt(createdAt + Cart.EXPIRES_AFTER).expireCarts())

        assertNotNull(cartRepository.findCart(held))
    }

    /** Fails to find due carts, as if the store couldn't be reached */
    private class UnreachableCartRepository(
        private val delegate: CartRepository,
        val cause: Exception = IllegalStateException("Store unreachable")
    ) : CartRepository by delegate {

        override suspend fun findDue(at: Instant, after: CartCursor?, size: Int): Page<Cart, CartCursor> = throw cause
    }

    @Test
    fun testExpireCartsReportsAFailureRatherThanThrowing() = runBlocking {
        val carts = UnreachableCartRepository(cartRepository)

        val result = serviceAt(createdAt, carts).expireCarts()

        assertEquals(listOf<ServiceEvent>(CartExpiryFailed(createdAt, carts.cause)), result)
        assertEquals(listOf<CartServiceError>(CartExpiryFailed(createdAt, carts.cause)), serviceLog.errors)
    }

    @Test
    fun testFindProductsListsOnlyThoseWithAValuePickedForEachAttribute() = runBlocking {
        val color = saveAttribute("Color")
        val lamp = ProductId.random()
        val chair = ProductId.random()
        productRepository.saveNew(lamp, "Lamp", attributes = mapOf(color to listOf("Blue")))
        productRepository.saveNew(chair, "Chair", attributes = mapOf(color to listOf("Red")))

        val found = service.findProducts(SortLanguage.ENGLISH, filter = filter(color to listOf("Blue"))).items.map { it.product.id }

        assertEquals(listOf(lamp), found)
    }

    @Test
    fun testFindFacetsNamesEachAttributeAndKeepsAPickedValueNoProductHas() = runBlocking {
        val color = saveAttribute("Color")
        productRepository.saveNew(ProductId.random(), "Lamp", attributes = mapOf(color to listOf("Blue")))
        productRepository.saveNew(ProductId.random(), "Chair", attributes = mapOf(color to listOf("Blue", "Red")))

        val facets = service.findFacets(ProductQuery.EVERY, filter(color to listOf("Red", "Purple")))

        assertEquals(listOf("Color"), facets.map { it.attribute.names.defaultName() })
        assertEquals(
            listOf(
                FacetValueView(value("Blue"), count = 2, picked = false),
                FacetValueView(value("Red"), count = 1, picked = true),
                FacetValueView(value("Purple"), count = 0, picked = true)
            ),
            facets.single().values
        )
    }

    @Test
    fun testFindFacetsLeavesOutAnAttributeThatDoesNotExist() = runBlocking {
        val facets = service.findFacets(ProductQuery.EVERY, filter(AttributeId.random() to listOf("Blue")))

        assertEquals(emptyList(), facets)
    }

    /** Saves an attribute named [name] in English */
    private suspend fun saveAttribute(name: String): AttributeId {
        val created = Attribute.create(AttributeId.random(), mapOf("en" to name), Instant.parse("2026-01-01T12:00:00Z")).unwrap()
        attributeRepository.save(created).unwrap()
        return created.attributeId
    }

    private fun filter(vararg values: Pair<AttributeId, List<String>>) = ProductFilter.of(values.toMap()).unwrap()

    private fun value(value: String) = AttributeValue.of(value).unwrap()
}
