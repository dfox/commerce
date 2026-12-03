package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.catalog.family.FamilyProduct
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.service.Actor
import io.dfox.commerce.service.Recorded
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.backoffice.EntityHistoryServiceError.EntityNotFound
import io.dfox.commerce.service.backoffice.EntityHistoryServiceError.VersionNotFound
import io.dfox.commerce.service.coVerifyCalled
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.catalog.product.sku
import kotlin.test.assertFailsWith
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

class EntityHistoryServiceTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val entityEvents = mockk<EntityEvents>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val service = EntityHistoryService(entityEvents, serviceLog)

    private val productId = ProductId.random()
    private val cartId = CartId.random()

    init {
        coEvery { entityEvents.findOrderEvents(any()) } returns emptyList()
    }

    /** The events as their topic would hold them, written by work that had no correlation ID and named no actor */
    private fun <E : Any> List<E>.recorded(): List<Recorded<E>> = map { event -> Recorded(event, correlationId = null, actor = null, via = null) }

    // Versions 0 to 4, each costing a dollar more than the one before, from $10.00
    private fun productWithFiveVersions() {
        val created = Product.create(
            productId,
            sku = "LAMP-1",
            texts = ProductTranslations.default("Lamp", "A lamp").unwrap().toInput(),
            attributes = emptyMap(),
            price = cents(1000),
            createdAt = at
        ).unwrap()
        val events = mutableListOf<ProductEvent>(created)
        var product = Product.applyCreate(created)
        for (version in 1..4) {
            val repriced = checkNotNull(product.update(product.translations.toInput(), emptyMap(), cents(1000L + version * 100), at).unwrap())
            events += repriced
            product = product.applyEvent(repriced)
        }
        coEvery { entityEvents.findProductEvents(productId) } returns events.recorded()
    }

    // Version 2, holding 1 of the product and then 3
    private fun cartWithThreeVersions() {
        val created = Cart.create(cartId, ShopperId.random(), at)
        val added = Cart.applyCreate(created).addItem(productId, productVersion = 0, quantity = 1, at).unwrap()
        val updated = Cart.applyCreate(created).applyEvent(added).updateQuantity(productId, quantity = 3, at).unwrap()
        coEvery { entityEvents.findCartEvents(cartId) } returns listOf(created, added, updated).recorded()
    }

    @Test
    fun `find events gives a page at a time newest first`() = runBlocking {
        productWithFiveVersions()
        val product = EntityRef.Product(productId)

        val first = service.findEvents(product, size = 2).unwrap()
        val second = service.findEvents(product, first.next, size = 2).unwrap()
        val last = service.findEvents(product, second.next, size = 2).unwrap()

        assertEquals(
            listOf(listOf(4, 3), listOf(2, 1), listOf(0)),
            listOf(first, second, last).map { page -> page.items.map { it.event.sequenceNumber } }
        )
        assertEquals(null, last.next)
    }

    @Test
    fun `find events keeps the work each event was written for`() = runBlocking {
        val shopper = Actor.Shopper(ShopperId.random())
        val request = Uuid.random()
        val run = Uuid.random()
        val created = Cart.create(cartId, shopper.shopperId, at)
        val expired = Cart.applyCreate(created).expire(at + Cart.EXPIRES_AFTER).unwrap()
        coEvery { entityEvents.findCartEvents(cartId) } returns listOf(
            Recorded(created, request, shopper, via = null),
            Recorded(expired, run, Actor.Process("cart-expiry"), via = "cart-expiry")
        )

        val events = service.findEvents(EntityRef.Cart(cartId)).unwrap().items

        assertEquals(
            listOf(
                Recorded(EntityEvent.Cart(expired), run, Actor.Process("cart-expiry"), via = "cart-expiry"),
                Recorded(EntityEvent.Cart(created), request, shopper, via = null)
            ),
            events
        )
    }

    @Test
    fun `find version gives the product as it was after that event`() = runBlocking {
        productWithFiveVersions()

        val product = assertIs<EntityVersionView.Product>(service.findVersion(EntityRef.Product(productId), 2).unwrap()).product

        assertEquals(2, product.version)
        assertEquals(Money.usd(1200).unwrap(), product.price)
    }

    @Test
    fun `a cart is rebuilt from its events at each version`() = runBlocking {
        cartWithThreeVersions()
        val cart = EntityRef.Cart(cartId)

        val versions = (0..2).map { version -> assertIs<EntityVersionView.Cart>(service.findVersion(cart, version).unwrap()).cart }

        assertEquals(listOf(emptyList(), listOf(1), listOf(3)), versions.map { version -> version.items.map { it.quantity } })
    }

    @Test
    fun `each kind of entity is rebuilt as its own aggregate`() = runBlocking {
        val attribute = Attribute.create(AttributeId.random(), mapOf("en" to "Colour"), at).unwrap()
        coEvery { entityEvents.findAttributeEvents(attribute.attributeId) } returns listOf(attribute).recorded()
        val showcaseCreated = Showcase.create(ShowcaseId.random(), ShowcaseName.HOME, emptyList(), at).unwrap()
        val featured = Showcase.applyCreate(showcaseCreated).addProduct(productId, at).unwrap()
        coEvery { entityEvents.findShowcaseEvents(showcaseCreated.showcaseId) } returns listOf(showcaseCreated, featured).recorded()
        val familyCreated = ProductFamily.create(
            ProductFamilyId.random(),
            mapOf("en" to ProductTextInput("Dog Lead", "A lead")),
            listOf(attribute.attributeId),
            at
        ).unwrap()
        val blackLead = VariantValues.parse(mapOf(attribute.attributeId to "Black")).unwrap()
        coEvery { entityEvents.findProductFamilyEvents(familyCreated.familyId) } returns
            listOf(familyCreated, checkNotNull(ProductFamily.applyCreate(familyCreated).addProduct(productId, blackLead, at).unwrap())).recorded()
        val started = Checkout.create(
            CheckoutId.random(),
            cartId = cartId,
            cartVersion = 2,
            reservationId = ReservationId.random(),
            lines = listOf(CheckoutLine(productId, quantity = 1, unitPrice = Money.usd(1000).unwrap())),
            expiresAt = at + 10.minutes,
            at = at
        )
        coEvery { entityEvents.findCheckoutEvents(started.checkoutId) } returns
            listOf(started, Checkout.applyStarted(started).cancel(at).unwrap()).recorded()
        val requested = Reservation.request(
            ReservationRequest(ReservationId.random(), holder = "cart-1", lines = listOf(ReservationLine(productId, 1)), expiresAt = at + 10.minutes),
            at
        )
        coEvery { entityEvents.findReservationEvents(requested.reservationId) } returns
            listOf(requested, checkNotNull(Reservation.applyRequested(requested).release(ReleaseReason.REQUESTED, at).unwrap())).recorded()

        val colour = assertIs<EntityVersionView.Attribute>(service.findVersion(EntityRef.Attribute(attribute.attributeId), 0).unwrap())
        val showcase = assertIs<EntityVersionView.Showcase>(service.findVersion(EntityRef.Showcase(showcaseCreated.showcaseId), 1).unwrap())
        val family = assertIs<EntityVersionView.ProductFamily>(service.findVersion(EntityRef.ProductFamily(familyCreated.familyId), 1).unwrap())
        val checkout = assertIs<EntityVersionView.Checkout>(service.findVersion(EntityRef.Checkout(started.checkoutId), 1).unwrap())
        val reservation = assertIs<EntityVersionView.Reservation>(service.findVersion(EntityRef.Reservation(requested.reservationId), 1).unwrap())

        assertEquals("Colour", colour.attribute.names.nameFor(emptyList()))
        assertEquals(listOf(productId), showcase.showcase.products)
        assertEquals(listOf(FamilyProduct(productId, blackLead)), family.family.products)
        assertEquals(CheckoutStatus.Ended(EndReason.CANCELLED), checkout.checkout.status)
        assertEquals(ReservationStatus.Released(ReleaseReason.REQUESTED), reservation.reservation.status)
    }

    @Test
    fun `an entity with no events is not found and reported`() = runBlocking {
        val unknown = EntityRef.Order(OrderId.random())

        assertEquals(EntityNotFound(unknown), service.findEvents(unknown).getError())
        assertEquals(EntityNotFound(unknown), service.findVersion(unknown, 0).getError())
        coVerifyCalled(times = 2) { serviceLog.recordError(EntityNotFound(unknown)) }
    }

    @Test
    fun `an expired cart has nothing at its last version but each earlier one can still be seen`() = runBlocking {
        val created = Cart.create(cartId, ShopperId.random(), at)
        val added = Cart.applyCreate(created).addItem(productId, productVersion = 0, quantity = 1, at).unwrap()
        val expired = Cart.applyCreate(created).applyEvent(added).expire(at + Cart.EXPIRES_AFTER).unwrap()
        coEvery { entityEvents.findCartEvents(cartId) } returns listOf(created, added, expired).recorded()
        val cart = EntityRef.Cart(cartId)

        assertEquals(listOf(2, 1, 0), service.findEvents(cart).unwrap().items.map { it.event.sequenceNumber })
        assertEquals(listOf(1), assertIs<EntityVersionView.Cart>(service.findVersion(cart, 1).unwrap()).cart.items.map { it.quantity })
        assertEquals(VersionNotFound(cart, 2), service.findVersion(cart, 2).getError())
    }

    @Test
    fun `a version the entity never had is not found`() = runBlocking {
        cartWithThreeVersions()
        val cart = EntityRef.Cart(cartId)

        assertEquals(VersionNotFound(cart, 3), service.findVersion(cart, 3).getError())
        assertEquals(VersionNotFound(cart, -1), service.findVersion(cart, -1).getError())
    }

    @Test
    fun `an order is rebuilt with the returns it had at each version`() = runBlocking {
        val line = OrderLine(
            productId,
            sku = sku("LAMP-1"),
            translations = ProductTranslations.default("Lamp", "A lamp").unwrap(),
            quantity = 2,
            unitPrice = Money.usd(1000).unwrap(),
            photo = null
        )
        val placed = Order.place(OrderId.random(), cartId, lines = listOf(line), captureId = "capture-1", placedAt = at)
        val started = Order.applyPlaced(placed).startReturn(ReturnId.random(), mapOf(productId to 1), at).unwrap()
        coEvery { entityEvents.findOrderEvents(placed.orderId) } returns listOf(placed, started).recorded()
        val order = EntityRef.Order(placed.orderId)

        val versions = (0..1).map { version -> assertIs<EntityVersionView.Order>(service.findVersion(order, version).unwrap()).order }

        assertEquals(listOf(0, 1), versions.map { it.returns.size })
    }

    @Test
    fun `a page that holds nothing is a bug`() = runBlocking {
        productWithFiveVersions()

        val error = assertFailsWith<IllegalArgumentException> { service.findEvents(EntityRef.Product(productId), size = 0) }

        assertEquals("A page must hold at least one event, not 0", error.message)
    }
}
