package io.dfox.commerce.service.backoffice

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.product.changePrice
import io.dfox.commerce.domain.catalog.product.saveNew
import io.dfox.commerce.domain.catalog.product.sku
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
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.attributeRepository
import io.dfox.commerce.infrastructure.cartRepository
import io.dfox.commerce.infrastructure.checkoutRepository
import io.dfox.commerce.infrastructure.orderRepository
import io.dfox.commerce.infrastructure.productRepository
import io.dfox.commerce.infrastructure.messaging.TopicEntityEvents
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.reservationRepository
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.service.backoffice.EntityHistoryServiceError.EntityNotFound
import io.dfox.commerce.service.backoffice.EntityHistoryServiceError.VersionNotFound
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class EntityHistoryServiceTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val productId = ProductId.random()
    private val productRepository = servers.productRepository()
    private val attributeRepository = servers.attributeRepository()
    private val cartRepository = servers.cartRepository()
    private val checkoutRepository = servers.checkoutRepository()
    private val orderRepository = servers.orderRepository()
    private val reservationRepository = servers.reservationRepository()
    private val serviceLog = RecordingServiceLog()
    // Read from the topics the repositories save to
    private val service = EntityHistoryService(
        TopicEntityEvents(
            products = servers.log(TopicSpecs.products),
            attributes = servers.log(TopicSpecs.attributes),
            carts = servers.log(TopicSpecs.carts),
            checkouts = servers.log(TopicSpecs.checkouts),
            orders = servers.log(TopicSpecs.orders),
            reservations = servers.log(TopicSpecs.reservations),
            serviceLog
        ),
        serviceLog
    )

    // Versions 0 to 4, each costing a dollar more than the one before
    private suspend fun saveProductWithFiveVersions() {
        productRepository.saveNew(productId, name = "Lamp")
        (1..4).forEach { version -> productRepository.changePrice(productId, 1000L + version * 100) }
    }

    // Version 2, holding 1 of the product and then 3
    private suspend fun saveCart(): CartId = saveCartAt().id

    private suspend fun saveCartAt(): Cart {
        val id = CartId.random()
        val created = Cart.create(id, at)
        cartRepository.save(created).unwrap()
        val added = Cart.applyCreate(created).addItem(productId, productVersion = 0, quantity = 1, at).unwrap()
        cartRepository.save(added).unwrap()
        val updated = Cart.applyCreate(created).applyEvent(added).updateQuantity(productId, quantity = 3, at).unwrap()
        cartRepository.save(updated).unwrap()
        return Cart.applyCreate(created).applyEvent(added).applyEvent(updated)
    }

    @Test
    fun testFindEventsGivesAPageAtATimeNewestFirstFromTheTopic() = runBlocking {
        saveProductWithFiveVersions()
        val product = EntityRef.Product(productId)

        val first = service.findEvents(product, size = 2).unwrap()
        val second = service.findEvents(product, first.next, size = 2).unwrap()
        val last = service.findEvents(product, second.next, size = 2).unwrap()

        assertEquals(
            listOf(listOf(4, 3), listOf(2, 1), listOf(0)),
            listOf(first, second, last).map { page -> page.items.map { it.sequenceNumber } }
        )
        assertEquals(null, last.next)
    }

    @Test
    fun testFindVersionGivesTheProductAsItWasAfterThatEvent() = runBlocking {
        saveProductWithFiveVersions()

        val version = service.findVersion(EntityRef.Product(productId), 2).unwrap()

        val product = assertIs<EntityVersionView.Product>(version).product
        assertEquals(2, product.version)
        assertEquals(Money.usd(1200).unwrap(), product.price)
    }

    @Test
    fun testACartIsRebuiltFromItsEventsAtEachVersion() = runBlocking {
        val cart = EntityRef.Cart(saveCart())

        val events = service.findEvents(cart).unwrap().items
        val versions = (0..2).map { version ->
            assertIs<EntityVersionView.Cart>(service.findVersion(cart, version).unwrap()).cart
        }

        assertEquals(listOf(2, 1, 0), events.map { it.sequenceNumber })
        assertEquals(listOf(emptyList(), listOf(1), listOf(3)), versions.map { version -> version.items.map { it.quantity } })
    }

    @Test
    fun testAnAttributeKeepsItsEventsSoEachVersionCanBeSeen() = runBlocking {
        val id = AttributeId.random()
        val created = Attribute.create(id, mapOf("en" to "Colour"), at).unwrap()
        attributeRepository.save(created).unwrap()
        val renamed = Attribute.applyCreate(created).rename(mapOf("en" to "Color"), at).unwrap()
        attributeRepository.save(checkNotNull(renamed)).unwrap()
        val attribute = EntityRef.Attribute(id)

        val events = service.findEvents(attribute).unwrap().items
        val first = assertIs<EntityVersionView.Attribute>(service.findVersion(attribute, 0).unwrap()).attribute

        assertEquals(listOf(1, 0), events.map { it.sequenceNumber })
        assertEquals("Colour", first.names.nameFor(emptyList()))
    }

    @Test
    fun testACheckoutKeepsItsEventsSoEachVersionCanBeSeen() = runBlocking {
        val id = CheckoutId.random()
        val started = Checkout.create(
            id,
            cartId = CartId.random(),
            cartVersion = 2,
            reservationId = ReservationId.random(),
            lines = listOf(CheckoutLine(productId, quantity = 1, unitPrice = Money.usd(1000).unwrap())),
            expiresAt = at + 10.minutes,
            at = at
        )
        checkoutRepository.save(started).unwrap()
        checkoutRepository.save(Checkout.applyStarted(started).cancel(at).unwrap()).unwrap()
        val checkout = EntityRef.Checkout(id)

        val first = assertIs<EntityVersionView.Checkout>(service.findVersion(checkout, 0).unwrap()).checkout
        val last = assertIs<EntityVersionView.Checkout>(service.findVersion(checkout, 1).unwrap()).checkout

        assertEquals(CheckoutStatus.Active, first.status)
        assertEquals(CheckoutStatus.Ended(EndReason.CANCELLED), last.status)
    }

    @Test
    fun testAnOrderKeepsItsEventsSoEachVersionCanBeSeen() = runBlocking {
        val id = OrderId.random()
        val placed = Order.place(
            id,
            cartId = CartId.random(),
            lines = listOf(
                OrderLine(
                    productId,
                    sku = sku("SKU"),
                    translations = ProductTranslations.default("Lamp", "A description").unwrap(),
                    quantity = 1,
                    unitPrice = Money.usd(1000).unwrap(),
                    photo = null
                )
            ),
            captureId = "cap_test",
            placedAt = at
        )
        orderRepository.save(placed).unwrap()
        val order = EntityRef.Order(id)

        val events = service.findEvents(order).unwrap().items
        val first = assertIs<EntityVersionView.Order>(service.findVersion(order, 0).unwrap()).order

        assertEquals(listOf(0), events.map { it.sequenceNumber })
        assertEquals(id, first.id)
    }

    @Test
    fun testAReservationKeepsItsEventsSoEachVersionCanBeSeen() = runBlocking {
        val id = ReservationId.random()
        val request = ReservationRequest(id, holder = "cart-1", lines = listOf(ReservationLine(productId, 1)), expiresAt = at + 10.minutes)
        val requested = Reservation.request(request, at)
        reservationRepository.save(requested).unwrap()
        val released = Reservation.applyRequested(requested).release(ReleaseReason.REQUESTED, at).unwrap()
        reservationRepository.save(checkNotNull(released)).unwrap()
        val reservation = EntityRef.Reservation(id)

        val first = assertIs<EntityVersionView.Reservation>(service.findVersion(reservation, 0).unwrap()).reservation
        val last = assertIs<EntityVersionView.Reservation>(service.findVersion(reservation, 1).unwrap()).reservation

        assertEquals(ReservationStatus.Holding, first.status)
        assertEquals(ReservationStatus.Released(ReleaseReason.REQUESTED), last.status)
    }

    @Test
    fun testAnExpiredCartsLogIsStillReadFromItsTopicThoughNothingIsLeftOnceItExpires() = runBlocking {
        val cart = saveCartAt()
        cartRepository.save(cart.expire(at + 31.days).unwrap()).unwrap()
        val entity = EntityRef.Cart(cart.id)

        val events = service.findEvents(entity).unwrap().items
        val beforeExpiry = assertIs<EntityVersionView.Cart>(service.findVersion(entity, 2).unwrap()).cart

        assertEquals(listOf(3, 2, 1, 0), events.map { it.sequenceNumber })
        assertEquals(listOf(3), beforeExpiry.items.map { it.quantity })
        assertEquals(VersionNotFound(entity, 3), service.findVersion(entity, 3).getError())
    }

    @Test
    fun testAnUnknownEntityIsNotFoundAndReported() = runBlocking {
        val unknown = EntityRef.Order(OrderId.random())

        assertEquals(EntityNotFound(unknown), service.findEvents(unknown).getError())
        assertEquals(EntityNotFound(unknown), service.findVersion(unknown, 0).getError())
        assertEquals(listOf(EntityNotFound(unknown), EntityNotFound(unknown)), serviceLog.errors)
    }

    @Test
    fun testAVersionTheEntityNeverHadIsNotFound() = runBlocking {
        val cart = EntityRef.Cart(saveCart())

        assertEquals(VersionNotFound(cart, 3), service.findVersion(cart, 3).getError())
        assertEquals(VersionNotFound(cart, -1), service.findVersion(cart, -1).getError())
    }
}
