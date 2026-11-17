package io.dfox.commerce

import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals

/** A node that's still starting, which refuses requests so the balancer tries another */
class StartingTest {

    @Test
    fun testANodeAnswers503WithRetryAfterUntilItHasStarted() = testApplication {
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
}
