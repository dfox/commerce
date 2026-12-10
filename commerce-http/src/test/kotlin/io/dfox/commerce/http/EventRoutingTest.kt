package io.dfox.commerce.http

import io.dfox.commerce.domain.sales.shopper.ShopperId
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import com.fasterxml.jackson.databind.JsonNode
import io.dfox.commerce.service.Actor
import io.dfox.commerce.service.Recorded
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.plugins.sse.sse
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.testApplication
import io.mockk.every
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import io.dfox.commerce.domain.inventory.StockReceived
import io.dfox.commerce.domain.sales.checkout.CheckoutCompletionBegan
import io.dfox.commerce.domain.sales.order.ReturnRefundFailed
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.payments.PaymentVoided
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** The domain's events as the event log in the UI reads them, from a mocked feed */
class EventRoutingTest {

    private val services = MockedServices()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    /** The event as its topic holds it, written for [correlationId] and [actor], and through [via] */
    private fun <E : Any> E.recorded(correlationId: Uuid? = null, actor: Actor? = null, via: String? = null): Recorded<E> =
        Recorded(this, correlationId, actor, via)

    /** Has every feed but the carts' send nothing */
    private fun onlyCarts() {
        every { services.eventFeed.products() } returns emptyFlow()
        every { services.eventFeed.stock() } returns emptyFlow()
        every { services.eventFeed.checkouts() } returns emptyFlow()
        every { services.eventFeed.orders() } returns emptyFlow()
        every { services.eventFeed.payments() } returns emptyFlow()
    }

    @Test
    fun `every family's events are sent each with its type and an ID that keeps its stream apart`() = testApplication {
        val cartId = CartId.random()
        val productId = ProductId.random()
        val created = Product.create(
            productId,
            sku = "LAMP-1",
            texts = mapOf("en" to ProductTextInput("Lamp", "A lamp")),
            attributes = emptyMap(),
            price = cents(1000),
            createdAt = at
        ).unwrap()
        val checkoutId = CheckoutId.random()
        val orderId = OrderId.random()
        every { services.eventFeed.carts() } returns flowOf(Cart.create(cartId, ShopperId.random(), at).recorded())
        every { services.eventFeed.products() } returns flowOf(created.recorded())
        every { services.eventFeed.stock() } returns flowOf(StockReceived(productId, sequenceNumber = 1, createdAt = at, quantity = 5).recorded())
        every { services.eventFeed.checkouts() } returns flowOf(CheckoutCompletionBegan(checkoutId, sequenceNumber = 1, createdAt = at).recorded())
        every { services.eventFeed.orders() } returns flowOf(ReturnRefundFailed(orderId, sequenceNumber = 1, createdAt = at, ReturnId.random()).recorded())
        every { services.eventFeed.payments() } returns
            flowOf(PaymentVoided(sequenceNumber = 1, createdAt = at, reference = "checkout-1", idempotencyKey = "void-1", authorizationId = "auth-1").recorded())
        routesOn(services)

        val received = mutableListOf<Pair<String?, String>>()
        adminClient { install(SSE) }.sse("/events") {
            // A heartbeat has no data
            incoming.filter { it.data != null }.take(6).toList().forEach { event ->
                received.add(event.id to commerceObjectMapper.readTree(event.data)["type"].asText())
            }
        }

        assertEquals(
            setOf(
                "cart:$cartId:0" to "CartCreated",
                "product:$productId:0" to "ProductCreated",
                "inventory:$productId:1" to "StockReceived",
                "checkout:$checkoutId:1" to "CheckoutCompletionBegan",
                "order:$orderId:1" to "ReturnRefundFailed",
                "payment:void-1" to "PaymentVoided"
            ),
            received.toSet()
        )
    }

    @Test
    fun `each event is sent with the work it was written for`() = testApplication {
        val shopperId = ShopperId.random()
        val request = Uuid.random()
        val created = Cart.create(CartId.random(), shopperId, at)
        val expired = Cart.applyCreate(created).expire(at + Cart.EXPIRES_AFTER).unwrap()
        every { services.eventFeed.carts() } returns flowOf(
            created.recorded(request, Actor.Shopper(shopperId)),
            expired.recorded(actor = Actor.Process("cart-expiry"), via = "cart-expiry"),
            created.recorded()
        )
        onlyCarts()
        routesOn(services)

        val received = mutableListOf<List<JsonNode?>>()
        adminClient { install(SSE) }.sse("/events") {
            incoming.filter { it.data != null }.take(3).toList().forEach { event ->
                val json = commerceObjectMapper.readTree(event.data)
                received.add(listOf(json["correlationId"], json["actor"], json["via"]))
            }
        }

        assertEquals(
            listOf(
                listOf("\"$request\"", """{"kind":"SHOPPER","id":"$shopperId"}""", "null"),
                listOf("null", """{"kind":"PROCESS","name":"cart-expiry"}""", "\"cart-expiry\""),
                listOf("null", "null", "null")
            ).map { fields -> fields.map(commerceObjectMapper::readTree) },
            received
        )
    }

    @Test
    fun `products are named in the default language whatever the reader asks`() = testApplication {
        val created = Product.create(
            ProductId.random(),
            sku = "LAMP-1",
            texts = mapOf("en" to ProductTextInput("Lamp", "A lamp"), "es" to ProductTextInput("Lámpara", "Una lámpara")),
            attributes = emptyMap(),
            price = cents(1000),
            createdAt = at
        ).unwrap()
        every { services.eventFeed.products() } returns flowOf(created.recorded())
        every { services.eventFeed.carts() } returns emptyFlow()
        every { services.eventFeed.stock() } returns emptyFlow()
        every { services.eventFeed.checkouts() } returns emptyFlow()
        every { services.eventFeed.orders() } returns emptyFlow()
        every { services.eventFeed.payments() } returns emptyFlow()
        routesOn(services)

        val names = mutableListOf<String>()
        adminClient { install(SSE) }.sse("/events", { header(HttpHeaders.AcceptLanguage, "es") }) {
            incoming.filter { it.data != null }.take(1).toList().forEach { event ->
                names.add(commerceObjectMapper.readTree(event.data)["name"].asText())
            }
        }

        assertEquals(listOf("Lamp"), names)
    }
}
