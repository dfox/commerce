package io.dfox.commerce.http

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.service.Actor
import io.dfox.commerce.service.backoffice.EntityRef
import io.dfox.commerce.service.sales.cart.CartServiceError
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import kotlinx.coroutines.currentCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Who each request is handled as, which is what the records it leads to say acted */
class ActorsTest {

    private val services = MockedServices()
    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val shopperId = ShopperId.random()
    private val order = EntityRef.Order(OrderId.random())

    /** The actor each service call was made as, in order */
    private val actors = mutableListOf<Actor?>()

    private fun actorsTest(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        routesOn(services, clock = { at })
        coEvery { services.photoService.findPhoto(any()) } coAnswers { actors.add(currentCoroutineContext()[Actor]); null }
        coEvery { services.cartService.findCart(any()) } coAnswers { actors.add(currentCoroutineContext()[Actor]); Err(CartServiceError.NoCart(firstArg())) }
        coEvery { services.entityHistoryService.findEvents(order, null) } coAnswers {
            actors.add(currentCoroutineContext()[Actor])
            Ok(Page(emptyList(), next = null))
        }
        block()
    }

    @Test
    fun `a request with no session is a visitor's`() = actorsTest {
        val _ = client.get("/photos/${PhotoId.random()}")

        assertEquals(listOf<Actor?>(Actor.Visitor), actors)
    }

    @Test
    fun `a request with a shopper's session is that shopper's`() = actorsTest {
        val _ = client.get("/cart") { header(HttpHeaders.Cookie, shopperCookie(shopperId, at + 1.hours)) }

        assertEquals(listOf<Actor?>(Actor.Shopper(shopperId)), actors)
    }

    @Test
    fun `a visitor who makes a cart does it as the shopper they become`() = actorsTest {
        val madeFor = mutableListOf<Pair<ShopperId, Actor?>>()
        coEvery { services.cartService.createCart(any(), signedIn = false) } coAnswers {
            // MockK hands over a value class's inside
            val shopper = ShopperId(firstArg<Uuid>())
            madeFor.add(shopper to currentCoroutineContext()[Actor])
            Err(CartServiceError.NoCart(shopper))
        }

        val _ = client.post("/cart")

        val (shopper, actor) = madeFor.single()
        assertEquals(Actor.Shopper(shopper), actor)
    }

    @Test
    fun `an admin's request is the admin's whether they signed in with a session or a token`() = actorsTest {
        val _ = client.get("/admin/entities/orders/${order.id}/events") { header(HttpHeaders.Cookie, adminCookie(signedInAt = at)) }
        val _ = client.get("/admin/entities/orders/${order.id}/events") { bearerAuth(TestRealm.token(subject = "simulated-admin")) }

        assertEquals(listOf<Actor?>(Actor.Admin(TestRealm.ADMIN), Actor.Admin("simulated-admin")), actors)
    }

    @Test
    fun `an admin who is also shopping is the admin on the admin's routes and the shopper in the shop`() = actorsTest {
        val both = createClient { defaultRequest { header(HttpHeaders.Cookie, "${adminCookie(signedInAt = at)}; ${shopperCookie(shopperId, at + 1.hours)}") } }

        val _ = both.get("/admin/entities/orders/${order.id}/events")
        val _ = both.get("/cart")

        assertEquals(listOf<Actor?>(Actor.Admin(TestRealm.ADMIN), Actor.Shopper(shopperId)), actors)
    }
}
