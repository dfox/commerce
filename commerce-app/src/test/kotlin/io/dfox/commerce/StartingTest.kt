package io.dfox.commerce

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** A node that's still starting, which refuses requests so the balancer tries another */
class StartingTest {

    @Test
    fun `a node answers 503 with Retry-After until it has started`() = testApplication {
        val started = AtomicBoolean()
        application {
            refuseUntilStarted { started.get() }
            routing { get("/products") { call.respondText("[]") } }
        }

        val starting = client.get("/products")
        assertEquals(HttpStatusCode.ServiceUnavailable, starting.status)
        assertEquals("5", starting.headers[HttpHeaders.RetryAfter])

        started.set(true)

        assertEquals(HttpStatusCode.OK, client.get("/products").status)
    }

    @Test
    fun `a browser loading a page while the node starts gets the page that reloads itself`() = testApplication {
        application {
            refuseUntilStarted { false }
            routing { get("/") { call.respondText("The shop") } }
        }

        // As a browser asks for a page
        val page = client.get("/") { header(HttpHeaders.Accept, "text/html,application/xhtml+xml,*/*;q=0.8") }
        val fetched = client.get("/") { header(HttpHeaders.Accept, "*/*") }

        assertEquals(HttpStatusCode.ServiceUnavailable, page.status)
        assertEquals("5", page.headers[HttpHeaders.RetryAfter])
        assertEquals(ContentType.Text.Html, page.contentType()?.withoutParameters())
        assertContains(page.bodyAsText(), """<meta http-equiv="refresh" content="5">""")
        assertEquals(HttpStatusCode.ServiceUnavailable, fetched.status)
        assertEquals("", fetched.bodyAsText())
    }
}
