package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.newProduct
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.ReservationEvent
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.Actor
import io.dfox.commerce.service.Recorded
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.inventory.published.ReservationId
import kotlin.uuid.Uuid
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/** Each entity's events, as its topic's log hands them over. How a log reads one stream is held to EventLogContract. */
class TopicEntityEventsTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val products = mockk<EventLog<ProductEvent>>()
    private val carts = mockk<EventLog<CartEvent>>()
    private val attributes = mockk<EventLog<AttributeEvent>>()
    private val productFamilies = mockk<EventLog<ProductFamilyEvent>>()
    private val showcases = mockk<EventLog<ShowcaseEvent>>()
    private val checkouts = mockk<EventLog<CheckoutEvent>>()
    private val orders = mockk<EventLog<OrderEvent>>()
    private val reservations = mockk<EventLog<ReservationEvent>>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val entityEvents = TopicEntityEvents(
        products,
        attributes,
        productFamilies,
        showcases,
        carts,
        checkouts,
        orders,
        reservations,
        serviceLog
    )

    // Version 2, holding 1 of a product and then 3
    private val cartId = CartId.random()
    private val cartEvents: List<CartEvent> = run {
        val productId = ProductId.random()
        val created = Cart.create(cartId, ShopperId.random(), at)
        val added = Cart.applyCreate(created).addItem(productId, productVersion = 0, quantity = 1, at).unwrap()
        val updated = Cart.applyCreate(created).applyEvent(added).updateQuantity(productId, quantity = 3, at).unwrap()
        listOf(created, added, updated)
    }

    private val shopper = Actor.Shopper(ShopperId.random())
    private val correlationId = CorrelationId.random()

    /** A record of [event] under [key], written for [shopper] in [correlationId]'s work, as a log hands it over */
    private fun <E : Any> record(key: String, event: E) =
        LogRecord(log = "carts", position = mockk(), key, Ok(event), correlationId, actor = shopper, via = Via("cart-expiry"))

    @Test
    fun `reads only the stream the entity's events are in and only its own from there with who each was for`() = runBlocking {
        val other = CartId.random()
        val readsStream = slot<(String) -> Boolean>()
        every { carts.streamOfKey(cartId.toString()) } returns "carts-1"
        every { carts.readAll(emptyList(), capture(readsStream)) } returns flowOf(
            record(cartId.toString(), cartEvents[0]),
            record(other.toString(), Cart.create(other, ShopperId.random(), at)),
            record(cartId.toString(), cartEvents[1]),
            record(cartId.toString(), cartEvents[2])
        )

        assertEquals(cartEvents.map { Recorded(it, correlationId.value, shopper, via = "cart-expiry") }, entityEvents.findCartEvents(cartId))
        assertTrue(readsStream.captured("carts-1"))
        assertFalse(readsStream.captured("carts-0"))
    }

    @Test
    fun `a record that can't be read is left out and reported`() = runBlocking {
        val product = newProduct(ProductId.random())
        every { products.streamOfKey(product.id.toString()) } returns "products-0"
        every { products.readAll(emptyList(), any()) } returns flowOf(
            LogRecord(log = "products", position = mockk(), product.id.toString(), Err(EventDecodeFailed("Unknown event")), correlationId = null)
        )

        assertEquals(emptyList(), entityEvents.findProductEvents(product.id))
        coVerifyCalled { serviceLog.recordError(EventDecodeFailed("Unknown event")) }
    }

    @Test
    fun `an entity with no events has none`() = runBlocking {
        val unknown = CartId.random()
        every { carts.streamOfKey(unknown.toString()) } returns "carts-0"
        every { carts.readAll(emptyList(), any()) } returns flowOf()

        assertEquals(emptyList(), entityEvents.findCartEvents(unknown))
    }

    @Test
    fun `each kind of entity is read from its own topic`() = runBlocking {
        val id = Uuid.random()
        val logs = listOf(attributes, productFamilies, showcases, checkouts, orders, reservations)
        logs.forEach { log ->
            every { log.streamOfKey(id.toString()) } returns "stream-0"
            every { log.readAll(emptyList(), any()) } returns flowOf()
        }

        assertEquals(emptyList(), entityEvents.findAttributeEvents(AttributeId(id)))
        assertEquals(emptyList(), entityEvents.findProductFamilyEvents(ProductFamilyId(id)))
        assertEquals(emptyList(), entityEvents.findShowcaseEvents(ShowcaseId(id)))
        assertEquals(emptyList(), entityEvents.findCheckoutEvents(CheckoutId(id)))
        assertEquals(emptyList(), entityEvents.findOrderEvents(OrderId(id)))
        assertEquals(emptyList(), entityEvents.findReservationEvents(ReservationId(id)))
        logs.forEach { log -> coVerifyCalled { log.readAll(emptyList(), any()) } }
    }
}
