package io.dfox.commerce.service.sales.cart

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.ProductFamilyRepository
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductChange.PriceChanged
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.newProduct
import io.dfox.commerce.domain.catalog.product.withPrice
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartCursor
import io.dfox.commerce.domain.sales.cart.CartError
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.domain.sales.cart.CheckoutInProgress
import io.dfox.commerce.domain.sales.cart.InvalidQuantity
import io.dfox.commerce.domain.sales.cart.ItemNotInCart
import io.dfox.commerce.domain.sales.cart.ProductVersionNotNewer
import io.dfox.commerce.domain.sales.cart.QuantityLimitExceeded
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
import io.dfox.commerce.domain.sales.checkout.CheckoutVersionConflict
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.catalog.search.AttributeValueCount
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.ProductSearch
import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.service.sales.cart.CartServiceError.CartExpiryFailed
import io.dfox.commerce.service.sales.cart.CartServiceError.CartRefused
import io.dfox.commerce.service.sales.cart.CartServiceError.NoCart
import io.dfox.commerce.service.sales.cart.CartServiceError.ShopperRefused
import io.dfox.commerce.service.sales.cart.CartServiceError.ShopperLeaveFailed
import io.dfox.commerce.domain.sales.shopper.Shopper
import io.dfox.commerce.domain.sales.shopper.ShopperAlreadyExists
import io.dfox.commerce.domain.sales.shopper.ShopperCursor
import io.dfox.commerce.domain.sales.shopper.ShopperEvent
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.shopper.ShopperNotFound
import io.dfox.commerce.domain.sales.shopper.ShopperRemoved
import io.dfox.commerce.domain.sales.shopper.ShopperRepository
import io.dfox.commerce.domain.sales.shopper.ShopperVersionConflict
import io.dfox.commerce.service.sales.cart.CartServiceError.InsufficientStock
import io.dfox.commerce.service.sales.cart.CartServiceError.ProductNotFound
import io.dfox.commerce.service.sales.cart.CartServiceError.ProductVersionNotFound
import io.dfox.commerce.service.sales.cart.CartServiceError.ProductsNotFound
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import io.dfox.commerce.domain.sales.cart.CartAlreadyExists
import kotlinx.coroutines.CancellationException
import kotlin.test.assertFailsWith
import kotlin.test.Test
import kotlin.time.Duration.Companion.days
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class CartServiceTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val cartRepository = mockk<CartRepository>()
    private val shopperRepository = mockk<ShopperRepository>()
    private val productRepository = mockk<ProductRepository>()
    private val productFamilyRepository = mockk<ProductFamilyRepository>()
    private val attributeRepository = mockk<AttributeRepository>()
    private val productSearch = mockk<ProductSearch>()
    private val inventory = mockk<Inventory>()
    private val checkoutRepository = mockk<CheckoutRepository>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val service = serviceAt(at)

    /** The cart service at [now], as a request or the sweep would run it */
    private fun serviceAt(now: Instant) =
        CartService(
            cartRepository,
            shopperRepository,
            productRepository,
            productFamilyRepository,
            attributeRepository,
            productSearch,
            inventory,
            checkoutRepository,
            serviceLog,
            clock = { now }
        )

    private val productA = newProduct(ProductId.random(), "Product A")
    private val productB = newProduct(ProductId.random(), "Product B")
    private val cartId = CartId.random()
    private val shopperId = ShopperId.random()

    // Using the cart below
    private val shopper = Shopper.applyCreate(Shopper.create(shopperId, cartId, at, signedIn = false))

    // Version 1, holding 1 of productA at its version 0
    private val cart = Cart.applyCreate(cartId, shopperId, at).let { cart -> cart.applyEvent(cart.addItem(productA.id, 0, 1, at).unwrap()) }

    // A facet lists the 20 values that most products have
    private val valuesPerFacet = 20

    // Every event each repository saved, in order
    private val cartSaves = mutableListOf<CartEvent>()
    private val shopperSaves = mutableListOf<ShopperEvent>()
    private val checkoutSaves = mutableListOf<CheckoutEvent>()

    init {
        coEvery { cartRepository.findCart(any()) } returns null
        coEvery { cartRepository.findCart(cartId) } returns cart
        coEvery { cartRepository.save(capture(cartSaves)) } returns Ok(Unit)
        coEvery { shopperRepository.findShopper(any()) } returns null
        coEvery { shopperRepository.findShopper(shopperId) } returns shopper
        coEvery { shopperRepository.save(capture(shopperSaves)) } returns Ok(Unit)
        coEvery { shopperRepository.findDue(any(), any(), any()) } returns Page(emptyList(), next = null)
        coEvery { checkoutRepository.findOpen(any()) } returns null
        coEvery { checkoutRepository.save(capture(checkoutSaves)) } returns Ok(Unit)
        coEvery { productFamilyRepository.findByIds(emptySet()) } returns emptyMap()
        coEvery { attributeRepository.findByIds(emptySet()) } returns emptyMap()
        catalogHas(productA, productB)
        available(productA.id to 10, productB.id to 10)
    }

    /** The catalog has each of [versions], and a product's latest is the last of its versions given */
    private fun catalogHas(vararg versions: Product) {
        val latest = versions.associateBy { it.id }
        coEvery { productRepository.findById(any()) } returns null
        coEvery { productRepository.findVersion(any(), any()) } returns null
        latest.forEach { (id, product) -> coEvery { productRepository.findById(id) } returns product }
        versions.forEach { product -> coEvery { productRepository.findVersion(product.id, product.version) } returns product }
        coEvery { productRepository.findByIds(any()) } answers {
            firstArg<Set<ProductId>>().mapNotNull { id -> latest[id] }.associateBy { it.id }
        }
    }

    /** Inventory has [stock] of each product available at [at], and none of any other */
    private fun available(vararg stock: Pair<ProductId, Int>) {
        val levels = stock.toMap()
        coEvery { inventory.findAvailability(any(), at) } answers {
            firstArg<Set<ProductId>>().associateWith { id -> levels[id] ?: 0 }
        }
    }

    /** The cart with [event] applied, as the cart repository then has it */
    private fun stored(cart: Cart, event: Cart.() -> Result<CartEvent, CartError>): Cart {
        val changed = cart.applyEvent(cart.event().unwrap())
        coEvery { cartRepository.findCart(cart.id) } returns changed
        return changed
    }

    private fun shortage(product: Product, requested: Int, available: Int) =
        InsufficientStock(listOf(ProductShortage(product.id, product.translations, requested, available)))

    /** A checkout of 1 of productA at $10.00 that holds the cart until [expiresAt] */
    private fun checkoutHolding(expiresAt: Instant = at + 10.minutes): Checkout {
        val checkout = Checkout.applyStarted(
            Checkout.create(
                CheckoutId.random(),
                cartId = cartId,
                cartVersion = 1,
                reservationId = ReservationId.random(),
                lines = listOf(CheckoutLine(productA.id, 1, Money.usd(1000).unwrap())),
                expiresAt = expiresAt,
                at = at
            )
        )
        coEvery { checkoutRepository.findById(checkout.id) } returns checkout
        coEvery { checkoutRepository.findOpen(cartId) } returns checkout
        val _ = stored(cart) { startCheckout(checkout.id, at) }
        return checkout
    }

    /** The cart's events once [checkout] has ended: letting the cart go, then adding 1 of productB */
    private fun endingThenAdding(checkout: Checkout): List<CartEvent> {
        val holding = cart.applyEvent(cart.startCheckout(checkout.id, at).unwrap())
        val ended = checkNotNull(holding.heldBy(checkout.id)).endCheckout(at)
        return listOf(ended, holding.applyEvent(ended).addItem(productB.id, 0, 1, at).unwrap())
    }

    /** The reservation an ended [checkout] gives back, which inventory releases */
    private fun releases(checkout: Checkout) {
        val reservation = Reservation.applyRequested(
            Reservation.request(
                ReservationRequest(
                    checkout.reservationId,
                    holder = cartId.toString(),
                    lines = listOf(ReservationLine(productA.id, 1)),
                    expiresAt = checkout.expiresAt
                ),
                at
            )
        )
        coEvery { inventory.release(checkout.reservationId, at) } returns Ok(reservation)
    }

    @Test
    fun `find listings shows the products the search found with what inventory has available`() = runBlocking {
        val unstocked = newProduct(ProductId.random(), "Unstocked")
        catalogHas(productA, productB, unstocked)
        available(productA.id to 6, productB.id to 10)
        coEvery { productSearch.searchListings(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, null, Page.SIZE) } returns
            Page(listOf(productB.id, unstocked.id, productA.id), next = null)

        val found = service.findListings(SortLanguage.ENGLISH).items

        assertEquals(listOf(productB.id to 10, unstocked.id to 0, productA.id to 6), found.map { it.product.id to it.available })
    }

    @Test
    fun `find listings asks the search in the reader's language for what they picked`() = runBlocking {
        val query = ProductQuery.of("lamp").unwrap()
        val filter = ProductFilter.of(mapOf(AttributeId.random() to listOf("Blue"))).unwrap()
        coEvery { productSearch.searchListings(query, filter, SortLanguage.SPANISH, null, Page.SIZE) } returns Page(emptyList(), next = null)

        val _ = service.findListings(SortLanguage.SPANISH, query, filter)

        coVerifyCalled { productSearch.searchListings(query, filter, SortLanguage.SPANISH, null, Page.SIZE) }
    }

    @Test
    fun `find listings leaves out a product the catalog does not have`() = runBlocking {
        coEvery { productSearch.searchListings(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, null, Page.SIZE) } returns
            Page(listOf(productA.id, ProductId.random()), next = null)

        assertEquals(listOf(productA.id), service.findListings(SortLanguage.ENGLISH).items.map { it.product.id })
    }

    // The family of black and red leads, whose first is the black one
    private val color = Attribute.applyCreate(Attribute.create(AttributeId.random(), mapOf("en" to "Color"), at).unwrap())
    private val newFamily = ProductFamily.applyCreate(
        ProductFamily.create(ProductFamilyId.random(), mapOf("en" to ProductTextInput("Lead", "A lead")), listOf(color.id), at).unwrap()
    )
    private val black = newProduct(ProductId.random(), "Lead, Black", priceMinorUnits = 1500)
    private val red = newProduct(ProductId.random(), "Lead, Red", priceMinorUnits = 1250)
    private val blackLead = black.inFamily("Black")
    private val redLead = red.inFamily("Red")
    private val leads = listOf(black to "Black", red to "Red").fold(newFamily) { family, (product, value) ->
        family.applyEvent(checkNotNull(family.addProduct(product.id, valuesOf(value), at).unwrap()))
    }

    private fun valuesOf(value: String) = VariantValues.parse(mapOf(color.id to value)).unwrap()

    private fun Product.inFamily(value: String) = applyEvent(checkNotNull(joinFamily(newFamily.id, valuesOf(value), at).unwrap()))

    private fun catalogHasLeads() {
        coEvery { productFamilyRepository.findByIds(setOf(leads.id)) } returns mapOf(leads.id to leads)
        coEvery { attributeRepository.findByIds(setOf(color.id)) } returns mapOf(color.id to color)
        available(black.id to 2, red.id to 3)
    }

    @Test
    fun `a family is one listing of all its products that shows the first`() = runBlocking {
        catalogHas(blackLead, redLead)
        catalogHasLeads()
        coEvery { productSearch.searchListings(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, null, Page.SIZE) } returns
            Page(listOf(redLead.id), next = null)

        val listing = service.findListings(SortLanguage.ENGLISH).items.single()

        assertEquals(
            ListingView(blackLead, available = 5, FamilyListing(leads, listOf(blackLead, redLead), listOf(FamilyOption(color, listOf(value("Black"), value("Red")))))),
            listing
        )
        assertEquals(redLead.price, listing.family?.lowestPrice)
        assertEquals(true, listing.family?.pricesDiffer)
    }

    @Test
    fun `a family shows the first product with the picked value`() = runBlocking {
        val filter = ProductFilter.of(mapOf(color.id to listOf("Red"))).unwrap()
        catalogHas(blackLead, redLead)
        catalogHasLeads()
        coEvery { productSearch.searchListings(ProductQuery.EVERY, filter, SortLanguage.ENGLISH, null, Page.SIZE) } returns
            Page(listOf(redLead.id), next = null)

        assertEquals(redLead, service.findListings(SortLanguage.ENGLISH, filter = filter).items.single().product)
    }

    @Test
    fun `a product that has not joined its family yet is not counted in it`() = runBlocking {
        catalogHas(blackLead, red)
        catalogHasLeads()
        coEvery { productSearch.searchListings(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, null, Page.SIZE) } returns
            Page(listOf(blackLead.id, red.id), next = null)

        val (family, alone) = service.findListings(SortLanguage.ENGLISH).items

        assertEquals(listOf(blackLead), family.family?.products)
        assertEquals(2, family.available)
        assertEquals(ListingView(red, available = 3, family = null), alone)
    }

    @Test
    fun `a family the search still has twice is listed once`() = runBlocking {
        catalogHas(blackLead, redLead)
        catalogHasLeads()
        coEvery { productSearch.searchListings(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, null, Page.SIZE) } returns
            Page(listOf(redLead.id, blackLead.id), next = null)

        assertEquals(1, service.findListings(SortLanguage.ENGLISH).items.size)
    }

    @Test
    fun `add item stores new item`() = runBlocking {
        val view = service.addItem(shopperId, productB.id, 3).unwrap()

        assertEquals(2, view.cart.version)
        assertEquals(3, view.cart.findItemByProductId(productB.id)?.quantity)
        assertEquals(listOf<CartEvent>(cart.addItem(productB.id, 0, 3, at).unwrap()), cartSaves)
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun `add item sums quantity of existing item`() = runBlocking {
        assertEquals(4, service.addItem(shopperId, productA.id, 3).unwrap().cart.findItemByProductId(productA.id)?.quantity)
        assertEquals(listOf<CartEvent>(cart.addItem(productA.id, 0, 3, at).unwrap()), cartSaves)
    }

    @Test
    fun `add item records the products latest version`() = runBlocking {
        catalogHas(productA, productB, productB.withPrice(1500))

        assertEquals(1, service.addItem(shopperId, productB.id, 1).unwrap().cart.findItemByProductId(productB.id)?.productVersion)
        assertEquals(listOf<CartEvent>(cart.addItem(productB.id, 1, 1, at).unwrap()), cartSaves)
    }

    @Test
    fun `add item reports shopper with no cart`() = runBlocking {
        val unknown = ShopperId.random()

        assertEquals(NoCart(unknown), service.addItem(unknown, productA.id, 1).getError())
        coVerifyCalled { serviceLog.recordError(NoCart(unknown)) }
    }

    @Test
    fun `add item reports unknown product without storing`() = runBlocking {
        val unknown = ProductId.random()

        assertEquals(ProductNotFound(unknown), service.addItem(shopperId, unknown, 1).getError())
        coVerifyCalled(times = 0) { cartRepository.save(any()) }
    }

    @Test
    fun `add item reports unknown product before invalid quantity`() = runBlocking {
        val unknown = ProductId.random()

        // The cart needs the product's version to handle the command, so the product is found first
        assertEquals(ProductNotFound(unknown), service.addItem(shopperId, unknown, 0).getError())
        assertEquals(CartRefused(InvalidQuantity(0)), service.addItem(shopperId, productB.id, 0).getError())
    }

    @Test
    fun `add item reports invalid quantity without storing`() = runBlocking {
        assertEquals(CartRefused(InvalidQuantity(0)), service.addItem(shopperId, productB.id, 0).getError())
        coVerifyCalled(times = 0) { cartRepository.save(any()) }
    }

    @Test
    fun `add item reports quantity limit exceeded`() = runBlocking {
        assertEquals(
            CartRefused(QuantityLimitExceeded(productA.id, 1, Cart.MAX_QUANTITY)),
            service.addItem(shopperId, productA.id, Cart.MAX_QUANTITY).getError()
        )
    }

    @Test
    fun `add item reports insufficient stock without storing`() = runBlocking {
        assertEquals(shortage(productB, requested = 11, available = 10), service.addItem(shopperId, productB.id, 11).getError())
        coVerifyCalled(times = 0) { cartRepository.save(any()) }
    }

    @Test
    fun `add item counts quantity already in cart`() = runBlocking {
        assertEquals(shortage(productA, requested = 11, available = 10), service.addItem(shopperId, productA.id, 10).getError())
    }

    @Test
    fun `add item accepts everything available`() = runBlocking {
        available(productA.id to 10, productB.id to 6)

        assertEquals(6, service.addItem(shopperId, productB.id, 6).unwrap().cart.findItemByProductId(productB.id)?.quantity)
    }

    @Test
    fun `add item reports product with no stock`() = runBlocking {
        available(productA.id to 10)

        assertEquals(shortage(productB, requested = 1, available = 0), service.addItem(shopperId, productB.id, 1).getError())
    }

    @Test
    fun `change item quantity stores quantity`() = runBlocking {
        val view = service.changeItemQuantity(shopperId, productA.id, 5).unwrap()

        assertEquals(5, view.cart.findItemByProductId(productA.id)?.quantity)
        assertEquals(listOf<CartEvent>(cart.updateQuantity(productA.id, 5, at).unwrap()), cartSaves)
    }

    @Test
    fun `change item quantity reports shopper with no cart`() = runBlocking {
        val unknown = ShopperId.random()

        assertEquals(NoCart(unknown), service.changeItemQuantity(unknown, productA.id, 5).getError())
    }

    @Test
    fun `change item quantity reports missing item`() = runBlocking {
        assertEquals(CartRefused(ItemNotInCart(productB.id)), service.changeItemQuantity(shopperId, productB.id, 5).getError())
    }

    @Test
    fun `change item quantity reports invalid quantity without storing`() = runBlocking {
        assertEquals(CartRefused(InvalidQuantity(0)), service.changeItemQuantity(shopperId, productA.id, 0).getError())
        coVerifyCalled(times = 0) { cartRepository.save(any()) }
    }

    @Test
    fun `change item quantity reports missing item before invalid quantity`() = runBlocking {
        assertEquals(CartRefused(ItemNotInCart(productB.id)), service.changeItemQuantity(shopperId, productB.id, 0).getError())
    }

    @Test
    fun `change item quantity reports insufficient stock on increase`() = runBlocking {
        assertEquals(shortage(productA, requested = 11, available = 10), service.changeItemQuantity(shopperId, productA.id, 11).getError())
        coVerifyCalled(times = 0) { cartRepository.save(any()) }
    }

    @Test
    fun `oversubscribed cart can decrease or keep quantity but not increase`() = runBlocking {
        // 5 in the cart, with only 2 left, since other carts bought the rest
        val _ = stored(cart) { updateQuantity(productA.id, 5, at) }
        available(productA.id to 2)

        assertEquals(shortage(productA, requested = 6, available = 2), service.changeItemQuantity(shopperId, productA.id, 6).getError())
        assertEquals(5, service.changeItemQuantity(shopperId, productA.id, 5).unwrap().cart.findItemByProductId(productA.id)?.quantity)
        assertEquals(3, service.changeItemQuantity(shopperId, productA.id, 3).unwrap().cart.findItemByProductId(productA.id)?.quantity)
    }

    @Test
    fun `remove item stores removal`() = runBlocking {
        assertNull(service.removeItem(shopperId, productA.id).unwrap().cart.findItemByProductId(productA.id))
        assertEquals(listOf<CartEvent>(cart.removeItem(productA.id, at).unwrap()), cartSaves)
    }

    @Test
    fun `remove item allowed with no stock left`() = runBlocking {
        available()

        assertNull(service.removeItem(shopperId, productA.id).unwrap().cart.findItemByProductId(productA.id))
    }

    @Test
    fun `remove item reports shopper with no cart`() = runBlocking {
        val unknown = ShopperId.random()

        assertEquals(NoCart(unknown), service.removeItem(unknown, productA.id).getError())
    }

    @Test
    fun `remove item reports missing item`() = runBlocking {
        assertEquals(CartRefused(ItemNotInCart(productB.id)), service.removeItem(shopperId, productB.id).getError())
    }

    @Test
    fun `changes rejected during checkout`() = runBlocking {
        val checkout = checkoutHolding()
        val expected = CartRefused(CheckoutInProgress(checkout.id))

        assertEquals(expected, service.addItem(shopperId, productB.id, 1).getError())
        assertEquals(expected, service.changeItemQuantity(shopperId, productA.id, 2).getError())
        assertEquals(expected, service.removeItem(shopperId, productA.id).getError())
        coVerifyCalled(times = 0) { cartRepository.save(any()) }
    }

    @Test
    fun `changes rejected while the checkout is being paid for even after it was due to expire`() = runBlocking {
        val checkout = checkoutHolding()
        val completing = checkout.applyEvent(checkout.beginCompletion(at).unwrap())
        coEvery { checkoutRepository.findById(checkout.id) } returns completing

        // A checkout being paid for doesn't expire, so it still holds the cart
        assertEquals(CartRefused(CheckoutInProgress(checkout.id)), serviceAt(at + 1.days).addItem(shopperId, productB.id, 1).getError())
        coVerifyCalled(times = 0) { cartRepository.save(any()) }
    }

    @Test
    fun `checkout in progress reported before other validation`() = runBlocking {
        val checkout = checkoutHolding()

        assertEquals(CartRefused(CheckoutInProgress(checkout.id)), service.addItem(shopperId, productB.id, 0).getError())
    }

    @Test
    fun `changes allowed once checkout has ended which lets the cart go`() = runBlocking {
        val checkout = checkoutHolding()
        coEvery { checkoutRepository.findById(checkout.id) } returns checkout.applyEvent(checkout.cancel(at).unwrap())
        releases(checkout)

        // The cart hears that its checkout ended at version 3, then changes
        assertEquals(4, service.addItem(shopperId, productB.id, 1).unwrap().cart.version)
        coVerifyCalled { inventory.release(checkout.reservationId, at) }
        assertEquals(endingThenAdding(checkout), cartSaves)
    }

    @Test
    fun `changes allowed once checkout has expired which ends it`() = runBlocking {
        val checkout = checkoutHolding(expiresAt = at - 1.minutes)
        releases(checkout)

        val changed = service.addItem(shopperId, productB.id, 1).unwrap().cart

        assertEquals(4, changed.version)
        assertNull(changed.checkoutId)
        assertEquals(listOf<CheckoutEvent>(checkout.expire(at).unwrap()), checkoutSaves)
        assertEquals(endingThenAdding(checkout), cartSaves)
    }

    @Test
    fun `an expired checkout that another request changed first still holds the cart`() = runBlocking {
        val checkout = checkoutHolding(expiresAt = at - 1.minutes)
        coEvery { checkoutRepository.save(checkout.expire(at).unwrap()) } returns Err(CheckoutVersionConflict(checkout.id, 1, 1))

        assertEquals(CartRefused(CheckoutInProgress(checkout.id)), service.addItem(shopperId, productB.id, 1).getError())
        coVerifyCalled(times = 0) { inventory.release(any(), any()) }
    }

    @Test
    fun `changes report cart changed when save conflicts`() = runBlocking {
        coEvery { cartRepository.save(cart.addItem(productB.id, 0, 1, at).unwrap()) } returns Err(CartVersionConflict(cartId, 2, 2))
        coEvery { cartRepository.save(cart.updateQuantity(productA.id, 5, at).unwrap()) } returns Err(CartVersionConflict(cartId, 2, 2))
        coEvery { cartRepository.save(cart.removeItem(productA.id, at).unwrap()) } returns Err(CartVersionConflict(cartId, 2, 2))
        val expected = CartRefused(CartVersionConflict(cartId, 2, 2))

        assertEquals(expected, service.addItem(shopperId, productB.id, 1).getError())
        assertEquals(expected, service.changeItemQuantity(shopperId, productA.id, 5).getError())
        assertEquals(expected, service.removeItem(shopperId, productA.id).getError())
    }

    @Test
    fun `find cart reports shopper with no cart`() = runBlocking {
        val unknown = ShopperId.random()

        assertEquals(NoCart(unknown), service.findCart(unknown).getError())
        coVerifyCalled { serviceLog.recordError(NoCart(unknown)) }
    }

    @Test
    fun `a cart view has every product in the cart with its totals`() = runBlocking {
        val _ = stored(cart) { addItem(productB.id, 0, 2, at) }

        val view = service.findCart(shopperId).unwrap()

        assertEquals(listOf(productA.id, productB.id), view.items.map { it.product.id })
        assertEquals(listOf(Money.usd(1000).unwrap(), Money.usd(2000).unwrap()), view.items.map { it.lineTotal })
        assertEquals(Money.usd(3000).unwrap(), view.total)
    }

    @Test
    fun `an empty cart totals zero`() = runBlocking {
        assertEquals(Money.zero(Money.USD), service.removeItem(shopperId, productA.id).unwrap().total)
    }

    @Test
    fun `find cart reports every product that is missing`() = runBlocking {
        val _ = stored(cart) { addItem(productB.id, 0, 2, at) }
        catalogHas()

        val error = ProductsNotFound(cartId, setOf(productA.id, productB.id))
        assertEquals(error, service.findCart(shopperId).getError())
        coVerifyCalled { serviceLog.recordError(error) }
    }

    @Test
    fun `find cart reports what changed since each was added`() = runBlocking {
        val _ = stored(cart) { addItem(productB.id, 0, 1, at) }
        catalogHas(productA, productA.withPrice(1500), productB)

        val changes = service.findCart(shopperId).unwrap().items.associate { it.product.id to it.changes }

        assertEquals(listOf(PriceChanged(Money.usd(1000).unwrap(), Money.usd(1500).unwrap())), changes[productA.id])
        assertEquals(emptyList(), changes[productB.id])
    }

    @Test
    fun `find cart ignores a price change after the checkout fixed it`() = runBlocking {
        // The checkout fixes productA at $10.00
        val _ = checkoutHolding()
        catalogHas(productA, productA.withPrice(1500), productB)

        assertEquals(emptyList(), service.findCart(shopperId).unwrap().items.single().changes)
    }

    @Test
    fun `find cart measures to current prices once the checkout has expired`() = runBlocking {
        val _ = checkoutHolding(expiresAt = at)
        catalogHas(productA, productA.withPrice(1500), productB)

        assertEquals(
            listOf(PriceChanged(Money.usd(1000).unwrap(), Money.usd(1500).unwrap())),
            service.findCart(shopperId).unwrap().items.single().changes
        )
    }

    @Test
    fun `acknowledging changes stops them being shown`() = runBlocking {
        catalogHas(productA, productA.withPrice(1500), productB)

        val view = service.acknowledgeChanges(shopperId, productA.id, 1).unwrap()

        assertEquals(1, view.cart.findItemByProductId(productA.id)?.productVersion)
        assertEquals(emptyList(), view.items.single().changes)
        assertEquals(listOf<CartEvent>(cart.changeProductVersion(productA.id, 1, at).unwrap()), cartSaves)
    }

    @Test
    fun `a change made after the shopper saw the product is still shown`() = runBlocking {
        // The shopper was shown version 1, and the product changes again before they acknowledge it
        val shown = productA.withPrice(1500)
        catalogHas(productA, shown, shown.withPrice(2000), productB)

        val view = service.acknowledgeChanges(shopperId, productA.id, 1).unwrap()

        assertEquals(listOf(PriceChanged(Money.usd(1500).unwrap(), Money.usd(2000).unwrap())), view.items.single().changes)
    }

    @Test
    fun `acknowledging changes rejects a version the product has not reached`() = runBlocking {
        assertEquals(ProductVersionNotFound(productA.id, 1), service.acknowledgeChanges(shopperId, productA.id, 1).getError())
        coVerifyCalled(times = 0) { cartRepository.save(any()) }
    }

    @Test
    fun `acknowledging changes twice is refused by the cart`() = runBlocking {
        catalogHas(productA, productA.withPrice(1500), productB)
        val _ = stored(cart) { changeProductVersion(productA.id, 1, at) }

        assertEquals(
            CartRefused(ProductVersionNotNewer(productA.id, 1, 1)),
            service.acknowledgeChanges(shopperId, productA.id, 1).getError()
        )
    }

    @Test
    fun `acknowledging changes rejects an unknown product`() = runBlocking {
        val unknown = ProductId.random()

        assertEquals(ProductNotFound(unknown), service.acknowledgeChanges(shopperId, unknown, 1).getError())
    }

    @Test
    fun `create cart saves an empty cart with a new ID and makes it a new shopper's`() = runBlocking {
        val newShopper = ShopperId.random()

        val created = service.createCart(newShopper, signedIn = false).unwrap()

        assertEquals(emptyList(), created.items)
        assertNotEquals(cartId, created.cart.id)
        assertEquals(listOf<CartEvent>(Cart.create(created.cart.id, newShopper, at)), cartSaves)
        assertEquals(listOf<ShopperEvent>(Shopper.create(newShopper, created.cart.id, at, signedIn = false)), shopperSaves)
    }

    @Test
    fun `create cart makes a signed-in shopper, who's kept when their cart expires`() = runBlocking {
        val newShopper = ShopperId.random()

        val created = service.createCart(newShopper, signedIn = true).unwrap()

        assertEquals(listOf<ShopperEvent>(Shopper.create(newShopper, created.cart.id, at, signedIn = true)), shopperSaves)
    }

    @Test
    fun `create cart refuses an anonymous shopper who has left, whose ID can't be used again, without saving a cart or reporting it`() = runBlocking {
        val left = ShopperId.random()
        coEvery { shopperRepository.save(any()) } returns Err(ShopperRemoved(left))

        assertEquals(ShopperRefused(ShopperRemoved(left)), service.createCart(left, signedIn = false).getError())
        assertEquals(emptyList(), cartSaves)
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun `create cart reports a shopper who left while their new cart was made as one who has left`() = runBlocking {
        coEvery { cartRepository.findCart(cartId) } returns null
        coEvery { shopperRepository.save(any()) } returns Err(ShopperNotFound(shopperId))

        assertEquals(ShopperRefused(ShopperRemoved(shopperId)), service.createCart(shopperId, signedIn = false).getError())
        assertEquals(emptyList(), cartSaves)
    }

    @Test
    fun `create cart gives a shopper whose cart expired a new one`() = runBlocking {
        coEvery { cartRepository.findCart(cartId) } returns null

        val created = service.createCart(shopperId, signedIn = false).unwrap()

        assertEquals(listOf<CartEvent>(Cart.create(created.cart.id, shopperId, at)), cartSaves)
        assertEquals(listOf(shopper.changeCart(created.cart.id, at).unwrap()), shopperSaves)
    }

    @Test
    fun `create cart gives a shopper who has a cart the one they have`() = runBlocking {
        assertEquals(cartId, service.createCart(shopperId, signedIn = false).unwrap().cart.id)
        assertEquals(emptyList(), cartSaves)
        assertEquals(emptyList(), shopperSaves)
    }

    @Test
    fun `create cart reports a shopper given a cart by another request first`() = runBlocking {
        val newShopper = ShopperId.random()
        val refused = ShopperAlreadyExists(newShopper)
        coEvery { shopperRepository.save(any()) } returns Err(refused)

        assertEquals(ShopperRefused(refused), service.createCart(newShopper, signedIn = false).getError())
        assertEquals(emptyList(), cartSaves)
        coVerifyCalled { serviceLog.recordError(ShopperRefused(refused)) }
    }

    @Test
    fun `find cart reports a shopper whose cart expired as having none`() = runBlocking {
        coEvery { cartRepository.findCart(cartId) } returns null

        assertEquals(NoCart(shopperId), service.findCart(shopperId).getError())
    }

    @Test
    fun `expire carts expires every due cart a page at a time and reports how many`() = runBlocking {
        val later = at + Cart.EXPIRES_AFTER
        val first = Cart.applyCreate(CartId.random(), ShopperId.random(), at)
        val second = Cart.applyCreate(CartId.random(), ShopperId.random(), at)
        val after = CartCursor(at, first.id)
        coEvery { cartRepository.findDue(later, null, Page.SIZE) } returns Page(listOf(first), next = after)
        coEvery { cartRepository.findDue(later, after, Page.SIZE) } returns Page(listOf(second), next = null)

        assertEquals(listOf<ServiceEvent>(CartsExpired(later, 2)), serviceAt(later).expireCarts())
        assertEquals(listOf<CartEvent>(first.expire(later).unwrap(), second.expire(later).unwrap()), cartSaves)
        coVerifyCalled { serviceLog.recordEvent(CartsExpired(later, 2)) }
    }

    @Test
    fun `expire carts passes over a cart held by a checkout or changed since it was read`() = runBlocking {
        val later = at + Cart.EXPIRES_AFTER
        val held = Cart.applyCreate(CartId.random(), ShopperId.random(), at).let { cart -> cart.applyEvent(cart.startCheckout(CheckoutId.random(), at).unwrap()) }
        val changed = Cart.applyCreate(CartId.random(), ShopperId.random(), at)
        coEvery { cartRepository.findDue(later, null, Page.SIZE) } returns Page(listOf(held, changed), next = null)
        coEvery { cartRepository.save(changed.expire(later).unwrap()) } returns Err(CartVersionConflict(changed.id, 1, 1))

        assertEquals(emptyList(), serviceAt(later).expireCarts())
        coVerifyCalled { cartRepository.save(changed.expire(later).unwrap()) }
        // Any event for the held cart, which is passed over without trying to save
        coVerifyCalled(times = 0) { cartRepository.save(match { event -> event.id == held.id }) }
    }

    @Test
    fun `expire carts has an expired cart's anonymous shopper leave, and keeps one who signed in or has another cart`() = runBlocking {
        val later = at + Cart.EXPIRES_AFTER
        val signedIn = Shopper.applyCreate(Shopper.create(ShopperId.random(), CartId.random(), at, signedIn = true))
        val moved = Shopper.applyCreate(Shopper.create(ShopperId.random(), CartId.random(), at, signedIn = false))
        val carts = listOf(cart, Cart.applyCreate(signedIn.cartId, signedIn.id, at), Cart.applyCreate(CartId.random(), moved.id, at))
        coEvery { shopperRepository.findShopper(signedIn.id) } returns signedIn
        coEvery { shopperRepository.findShopper(moved.id) } returns moved
        coEvery { cartRepository.findDue(later, null, Page.SIZE) } returns Page(carts, next = null)

        assertEquals(listOf<ServiceEvent>(CartsExpired(later, 3)), serviceAt(later).expireCarts())
        assertEquals(listOf(shopper.leave(cartId, later).unwrap()), shopperSaves)
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun `expire carts reports a shopper who couldn't leave, and still counts their cart`() = runBlocking {
        val later = at + Cart.EXPIRES_AFTER
        val conflict = ShopperVersionConflict(shopperId, currentVersion = 1, sequenceNumber = 1)
        coEvery { cartRepository.findDue(later, null, Page.SIZE) } returns Page(listOf(cart), next = null)
        coEvery { shopperRepository.save(shopper.leave(cartId, later).unwrap()) } returns Err(conflict)

        assertEquals(listOf<ServiceEvent>(CartsExpired(later, 1)), serviceAt(later).expireCarts())
        coVerifyCalled { serviceLog.recordError(ShopperRefused(conflict)) }
    }

    @Test
    fun `expire carts reports a shopper whose leaving threw, and carries on with the next cart`() = runBlocking {
        val later = at + Cart.EXPIRES_AFTER
        val down = IllegalStateException("Down")
        val other = Cart.applyCreate(Cart.create(CartId.random(), ShopperId.random(), at))
        coEvery { cartRepository.findDue(later, null, Page.SIZE) } returns Page(listOf(cart, other), next = null)
        coEvery { shopperRepository.save(shopper.leave(cartId, later).unwrap()) } throws down

        assertEquals(listOf<ServiceEvent>(CartsExpired(later, 2)), serviceAt(later).expireCarts())
        assertEquals(listOf<CartEvent>(cart.expire(later).unwrap(), other.expire(later).unwrap()), cartSaves)
        coVerifyCalled { serviceLog.recordError(ShopperLeaveFailed(later, shopperId, cause = down)) }
    }

    @Test
    fun `expire carts has each due shopper whose cart has gone leave, a page at a time, keeps one whose cart is there, and reports how many left`() = runBlocking {
        val later = at + Cart.EXPIRES_AFTER
        // Their cart expired without them leaving
        val gone = Shopper.applyCreate(Shopper.create(ShopperId.random(), cartId = CartId.random(), createdAt = at, signedIn = false))
        // Left since the page was read, so they're no longer found
        val leftSince = Shopper.applyCreate(Shopper.create(ShopperId.random(), cartId = CartId.random(), createdAt = at, signedIn = false))
        val after = ShopperCursor(at, shopper.id)
        coEvery { cartRepository.findDue(later, null, Page.SIZE) } returns Page(emptyList(), next = null)
        coEvery { shopperRepository.findDue(later, null, Page.SIZE) } returns Page(listOf(gone, shopper), next = after)
        coEvery { shopperRepository.findDue(later, after, Page.SIZE) } returns Page(listOf(leftSince), next = null)
        coEvery { shopperRepository.findShopper(gone.id) } returns gone

        assertEquals(listOf<ServiceEvent>(ShoppersLeft(later, 1)), serviceAt(later).expireCarts())
        assertEquals(listOf(gone.leave(gone.cartId, later).unwrap()), shopperSaves)
        coVerifyCalled { serviceLog.recordEvent(ShoppersLeft(later, 1)) }
    }

    @Test
    fun `expire carts with nothing due reports nothing`() = runBlocking {
        coEvery { cartRepository.findDue(at, null, Page.SIZE) } returns Page(emptyList(), next = null)

        assertEquals(emptyList(), service.expireCarts())
        coVerifyCalled(times = 0) { serviceLog.recordEvent(any()) }
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun `expire carts reports a failure rather than throwing`() = runBlocking {
        val cause = IllegalStateException("Store unreachable")
        coEvery { cartRepository.findDue(at, null, Page.SIZE) } throws cause

        assertEquals(listOf<ServiceEvent>(CartExpiryFailed(at, cause)), service.expireCarts())
        coVerifyCalled(times = 1) { serviceLog.recordError(CartExpiryFailed(at, cause)) }
    }

    @Test
    fun `find product gives it with how many are available and the attributes it has`() = runBlocking {
        val color = Attribute.applyCreate(Attribute.create(AttributeId.random(), mapOf("en" to "Color"), at).unwrap())
        val lamp = newProduct(ProductId.random(), "Lamp", attributes = mapOf(color.id to listOf("Blue")))
        catalogHas(lamp)
        available(lamp.id to 4)
        coEvery { attributeRepository.findByIds(setOf(color.id)) } returns mapOf(color.id to color)

        assertEquals(ProductDetailsView(lamp, available = 4, attributes = mapOf(color.id to color), family = null), service.findProduct(lamp.id).unwrap())
    }

    @Test
    fun `find product gives its family with what each of its products has available`() = runBlocking {
        catalogHas(blackLead, redLead)
        catalogHasLeads()
        coEvery { productFamilyRepository.findById(leads.id) } returns leads

        val found = service.findProduct(redLead.id).unwrap()

        val options = listOf(FamilyOption(color, listOf(value("Black"), value("Red"))))
        assertEquals(redLead, found.product)
        assertEquals(
            FamilyDetailsView(FamilyListing(leads, listOf(blackLead, redLead), options), mapOf(black.id to 2, red.id to 3)),
            found.family
        )
    }

    @Test
    fun `find product gives no family that does not list it`() = runBlocking {
        catalogHas(redLead)
        catalogHasLeads()
        coEvery { productFamilyRepository.findById(leads.id) } returns newFamily

        assertNull(service.findProduct(redLead.id).unwrap().family)
    }

    @Test
    fun `find product of one that does not exist is not found`() = runBlocking {
        val unknown = ProductId.random()

        assertEquals(ProductNotFound(unknown), service.findProduct(unknown).getError())
        coVerifyCalled { serviceLog.recordError(ProductNotFound(unknown)) }
    }

    @Test
    fun `find facets names each attribute and keeps a picked value no product has`() = runBlocking {
        val color = Attribute.applyCreate(Attribute.create(AttributeId.random(), mapOf("en" to "Color"), at).unwrap())
        val filter = ProductFilter.of(mapOf(color.id to listOf("Red", "Purple"))).unwrap()
        coEvery { productSearch.countValues(ProductQuery.EVERY, filter, valuesPerFacet) } returns
            mapOf(color.id to listOf(AttributeValueCount(value("Blue"), 2), AttributeValueCount(value("Red"), 1)))
        coEvery { attributeRepository.findByIds(setOf(color.id)) } returns mapOf(color.id to color)

        val facets = service.findFacets(ProductQuery.EVERY, filter)

        assertEquals(listOf(color), facets.map { it.attribute })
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
    fun `find facets leaves out an attribute that does not exist`() = runBlocking {
        val unknown = AttributeId.random()
        val filter = ProductFilter.of(mapOf(unknown to listOf("Blue"))).unwrap()
        coEvery { productSearch.countValues(ProductQuery.EVERY, filter, valuesPerFacet) } returns emptyMap()
        coEvery { attributeRepository.findByIds(setOf(unknown)) } returns emptyMap()

        assertEquals(emptyList(), service.findFacets(ProductQuery.EVERY, filter))
    }

    @Test
    fun `find facets lists a picked value of an attribute no product counted`() = runBlocking {
        val filter = ProductFilter.of(mapOf(color.id to listOf("Red"))).unwrap()
        coEvery { productSearch.countValues(ProductQuery.EVERY, filter, valuesPerFacet) } returns emptyMap()
        coEvery { attributeRepository.findByIds(setOf(color.id)) } returns mapOf(color.id to color)

        assertEquals(
            listOf(FacetView(color, values = listOf(FacetValueView(value("Red"), count = 0, picked = true)))),
            service.findFacets(ProductQuery.EVERY, filter)
        )
    }

    @Test
    fun `a family shows the product the search found when none has the picked value`() = runBlocking {
        // The search can be a moment behind a product's values, so it can find one that no longer matches
        val filter = ProductFilter.of(mapOf(color.id to listOf("Green"))).unwrap()
        catalogHas(blackLead, redLead)
        catalogHasLeads()
        coEvery { productSearch.searchListings(ProductQuery.EVERY, filter, SortLanguage.ENGLISH, null, Page.SIZE) } returns
            Page(listOf(redLead.id), next = null)

        assertEquals(redLead, service.findListings(SortLanguage.ENGLISH, filter = filter).items.single().product)
    }

    @Test
    fun `a product whose family the catalog does not have yet is listed on its own`() = runBlocking {
        catalogHas(blackLead)
        coEvery { productFamilyRepository.findByIds(setOf(leads.id)) } returns emptyMap()
        available(blackLead.id to 2)
        coEvery { productSearch.searchListings(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, null, Page.SIZE) } returns
            Page(listOf(blackLead.id), next = null)

        assertEquals(ListingView(blackLead, available = 2, family = null), service.findListings(SortLanguage.ENGLISH).items.single())
    }

    @Test
    fun `change item quantity reports a product the catalog does not have without storing`() = runBlocking {
        catalogHas()

        assertEquals(ProductNotFound(productA.id), service.changeItemQuantity(shopperId, productA.id, 2).getError())
        coVerifyCalled(times = 0) { cartRepository.save(any()) }
    }

    @Test
    fun `find cart throws when the version of a product it added is missing`() = runBlocking {
        coEvery { productRepository.findVersion(productA.id, 0) } returns null

        val error = assertFailsWith<IllegalStateException> { service.findCart(shopperId) }

        assertEquals(
            "Product ${productA.id} has no version 0, although products and their history are never deleted",
            error.message
        )
    }

    @Test
    fun `create cart reports a cart that could not be saved`() = runBlocking {
        val refused = CartAlreadyExists(cartId)
        coEvery { cartRepository.save(any()) } returns Err(refused)

        assertEquals(CartRefused(refused), service.createCart(ShopperId.random(), signedIn = false).getError())
        coVerifyCalled { serviceLog.recordError(CartRefused(refused)) }
    }

    @Test
    fun `expire carts lets cancellation through`() = runBlocking {
        coEvery { cartRepository.findDue(at, null, Page.SIZE) } throws CancellationException("Cancelled")

        val _ = assertFailsWith<CancellationException> { service.expireCarts() }
    }

    private fun value(value: String) = AttributeValue.of(value).unwrap()

    // The account an anonymous shopper signs in to, and its cart, at version 1, holding 2 of productB
    private val account = ShopperId.random()
    private val accountCartId = CartId.random()
    private val accountCart = Cart.applyCreate(accountCartId, account, at).let { cart -> cart.applyEvent(cart.addItem(productB.id, 0, 2, at).unwrap()) }
    private val accountShopper = Shopper.applyCreate(Shopper.create(account, accountCartId, at, signedIn = true))

    /** The account has its shopper and its cart */
    private fun accountHasCart() {
        coEvery { shopperRepository.findShopper(account) } returns accountShopper
        coEvery { cartRepository.findCart(accountCartId) } returns accountCart
    }

    @Test
    fun `moving a cart to an account with none makes it the account's cart, and the anonymous shopper leaves`() = runBlocking {
        service.moveCart(shopperId, account).unwrap()

        assertEquals(listOf(cart.changeOwner(account, at).unwrap()), cartSaves)
        assertEquals(listOf(Shopper.create(account, cartId, at, signedIn = true), shopper.leave(cartId, at).unwrap()), shopperSaves)
    }

    @Test
    fun `moving a cart to an account whose cart expired makes it the account's cart`() = runBlocking {
        coEvery { shopperRepository.findShopper(account) } returns accountShopper

        service.moveCart(shopperId, account).unwrap()

        assertEquals(listOf(accountShopper.changeCart(cartId, at).unwrap(), shopper.leave(cartId, at).unwrap()), shopperSaves)
    }

    @Test
    fun `moving a cart to an account with one leaves it waiting to be merged`() = runBlocking {
        accountHasCart()

        service.moveCart(shopperId, account).unwrap()

        assertEquals(listOf(cart.changeOwner(account, at).unwrap()), cartSaves)
        assertEquals(listOf(accountShopper.receiveCart(cartId, open = false, at).unwrap(), shopper.leave(cartId, at).unwrap()), shopperSaves)
    }

    @Test
    fun `moving a cart a checkout holds makes it the account's cart, so the shopper still sees their checkout`() = runBlocking {
        accountHasCart()
        val checkout = checkoutHolding()
        val held = cart.applyEvent(cart.startCheckout(checkout.id, at).unwrap())

        service.moveCart(shopperId, account).unwrap()

        assertEquals(listOf(held.changeOwner(account, at).unwrap()), cartSaves)
        assertEquals(listOf(accountShopper.receiveCart(cartId, open = true, at).unwrap(), shopper.leave(cartId, at).unwrap()), shopperSaves)
    }

    @Test
    fun `moving the cart of a visitor with none does nothing`() = runBlocking {
        service.moveCart(ShopperId.random(), account).unwrap()

        assertEquals(emptyList(), cartSaves)
        assertEquals(emptyList(), shopperSaves)
    }

    @Test
    fun `signing in again finishes a move that stopped after the cart moved`() = runBlocking {
        coEvery { cartRepository.findCart(cartId) } returns cart.applyEvent(cart.changeOwner(account, at).unwrap())

        service.moveCart(shopperId, account).unwrap()

        assertEquals(emptyList(), cartSaves)
        assertEquals(listOf(Shopper.create(account, cartId, at, signedIn = true), shopper.leave(cartId, at).unwrap()), shopperSaves)
    }

    @Test
    fun `an anonymous shopper who can't leave after their cart moved is reported, and the move still succeeds`() = runBlocking {
        val conflict = ShopperVersionConflict(shopperId, currentVersion = 1, sequenceNumber = 1)
        coEvery { shopperRepository.save(shopper.leave(cartId, at).unwrap()) } returns Err(conflict)

        assertEquals(Ok(Unit), service.moveCart(shopperId, account))
        coVerifyCalled { serviceLog.recordError(ShopperRefused(conflict)) }
    }

    @Test
    fun `moving a cart that another request changed first is refused`() = runBlocking {
        val refused = CartVersionConflict(cartId, 2, 2)
        coEvery { cartRepository.save(any()) } returns Err(refused)

        assertEquals(CartRefused(refused), service.moveCart(shopperId, account).getError())
        assertEquals(emptyList(), shopperSaves)
        coVerifyCalled { serviceLog.recordError(CartRefused(refused)) }
    }

    // The account with the moved cart waiting to be merged into its own
    private val waiting = cart.applyEvent(cart.changeOwner(account, at).unwrap())
    private val accountWaiting = accountShopper.applyEvent(accountShopper.receiveCart(cartId, open = false, at).unwrap())

    /** The account has its cart, with the moved cart waiting */
    private fun accountHasWaitingCart() {
        coEvery { shopperRepository.findShopper(account) } returns accountWaiting
        coEvery { cartRepository.findCart(accountCartId) } returns accountCart
        coEvery { cartRepository.findCart(cartId) } returns waiting
    }

    @Test
    fun `a waiting cart is merged into the account's when it's next used, and removed`() = runBlocking {
        accountHasWaitingCart()
        val merging = accountCart.merge(waiting, at).unwrap()
        // Read before the merge, and then after it
        coEvery { cartRepository.findCart(accountCartId) } returnsMany listOf(accountCart, accountCart.applyEvent(merging))

        val view = service.findCart(account).unwrap()

        assertEquals(listOf(merging, waiting.mergeInto(accountCartId, at).unwrap()), cartSaves)
        assertEquals(listOf(accountWaiting.cartMerged(cartId, at).unwrap()), shopperSaves)
        assertEquals(listOf(productB.id to 2, productA.id to 1), view.items.map { it.product.id to it.item.quantity })
    }

    @Test
    fun `a waiting cart waits while a checkout holds it`() = runBlocking {
        accountHasWaitingCart()
        val checkout = checkoutHolding()
        coEvery { cartRepository.findCart(cartId) } returns waiting.applyEvent(waiting.startCheckout(checkout.id, at).unwrap())

        assertEquals(accountCartId, service.findCart(account).unwrap().cart.id)
        assertEquals(emptyList(), cartSaves)
        assertEquals(emptyList(), shopperSaves)
    }

    @Test
    fun `a waiting cart that's gone no longer waits`() = runBlocking {
        accountHasWaitingCart()
        coEvery { cartRepository.findCart(cartId) } returns null

        val _ = service.findCart(account).unwrap()

        assertEquals(emptyList(), cartSaves)
        assertEquals(listOf(accountWaiting.cartMerged(cartId, at).unwrap()), shopperSaves)
    }

    @Test
    fun `a waiting cart becomes the account's cart when the account's has expired`() = runBlocking {
        accountHasWaitingCart()
        coEvery { cartRepository.findCart(accountCartId) } returns null
        val changed = accountWaiting.changeCart(cartId, at).unwrap()
        coEvery { shopperRepository.findShopper(account) } returnsMany listOf(accountWaiting, accountWaiting.applyEvent(changed))

        assertEquals(cartId, service.findCart(account).unwrap().cart.id)
        assertEquals(emptyList(), cartSaves)
        assertEquals(listOf(changed, accountWaiting.applyEvent(changed).cartMerged(cartId, at).unwrap()), shopperSaves)
    }

    @Test
    fun `a merge that fails is reported, and the shopper still gets their cart, for their next request to try again`() = runBlocking {
        accountHasWaitingCart()
        val refused = CartVersionConflict(accountCartId, 1, 2)
        coEvery { cartRepository.save(any()) } returns Err(refused)

        assertEquals(accountCartId, service.findCart(account).unwrap().cart.id)
        assertEquals(emptyList(), shopperSaves)
        coVerifyCalled { serviceLog.recordError(CartRefused(refused)) }
    }

    @Test
    fun `a merge that stopped after the items were added finishes without adding them twice`() = runBlocking {
        accountHasWaitingCart()
        val merged = accountCart.applyEvent(accountCart.merge(waiting, at).unwrap())
        coEvery { cartRepository.findCart(accountCartId) } returns merged

        val _ = service.findCart(account).unwrap()

        assertEquals(listOf(waiting.mergeInto(accountCartId, at).unwrap()), cartSaves)
        assertEquals(listOf(accountWaiting.cartMerged(cartId, at).unwrap()), shopperSaves)
    }
}
