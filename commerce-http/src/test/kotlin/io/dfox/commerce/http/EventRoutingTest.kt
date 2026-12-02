package io.dfox.commerce.http

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** The domain's events as the event log in the UI reads them, from a mocked feed */
class EventRoutingTest {

    private val services = MockedServices()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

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
        every { services.eventFeed.carts() } returns flowOf(Cart.create(cartId, at))
        every { services.eventFeed.products() } returns flowOf(created)
        every { services.eventFeed.stock() } returns emptyFlow()
        every { services.eventFeed.checkouts() } returns emptyFlow()
        every { services.eventFeed.orders() } returns emptyFlow()
        every { services.eventFeed.payments() } returns emptyFlow()
        routesOn(services)

        val received = mutableListOf<Pair<String?, String>>()
        createClient { install(SSE) }.sse("/events") {
            // A heartbeat has no data
            incoming.filter { it.data != null }.take(2).toList().forEach { event ->
                received.add(event.id to commerceObjectMapper.readTree(event.data)["type"].asText())
            }
        }

        assertEquals(setOf("$cartId:0" to "CartCreated", "product:$productId:0" to "ProductCreated"), received.toSet())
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
        every { services.eventFeed.products() } returns flowOf(created)
        every { services.eventFeed.carts() } returns emptyFlow()
        every { services.eventFeed.stock() } returns emptyFlow()
        every { services.eventFeed.checkouts() } returns emptyFlow()
        every { services.eventFeed.orders() } returns emptyFlow()
        every { services.eventFeed.payments() } returns emptyFlow()
        routesOn(services)

        val names = mutableListOf<String>()
        createClient { install(SSE) }.sse("/events", { header(HttpHeaders.AcceptLanguage, "es") }) {
            incoming.filter { it.data != null }.take(1).toList().forEach { event ->
                names.add(commerceObjectMapper.readTree(event.data)["name"].asText())
            }
        }

        assertEquals(listOf("Lamp"), names)
    }
}
