package io.dfox.commerce

import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import kotlinx.coroutines.currentCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/** Each request is handled with a correlation ID, which it sends back */
class CorrelationIdsTest {

    // Answers with the correlation ID the route is handled with
    private fun correlationIdsTest(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application {
            correlateRequests()
            routing { get("/products") { call.respondText(currentCoroutineContext()[CorrelationId].toString()) } }
        }
        block()
    }

    @Test
    fun `a request without an ID is given one that comes back and the route is handled with`() = correlationIdsTest {
        val response = client.get("/products")

        val correlationId = assertNotNull(response.headers[HttpHeaders.XCorrelationId]?.let(CorrelationId::parse))
        assertEquals(correlationId.toString(), response.bodyAsText())
    }

    @Test
    fun `a client's own ID is kept when it is a UUID`() = correlationIdsTest {
        val correlationId = CorrelationId.random()

        val response = client.get("/products") { header(HttpHeaders.XCorrelationId, correlationId.toString()) }

        assertEquals(correlationId.toString(), response.headers[HttpHeaders.XCorrelationId])
        assertEquals(correlationId.toString(), response.bodyAsText())
    }

    @Test
    fun `a client's ID that isn't a UUID is replaced`() = correlationIdsTest {
        val response = client.get("/products") { header(HttpHeaders.XCorrelationId, "order-123") }

        assertNotEquals("order-123", response.headers[HttpHeaders.XCorrelationId])
        assertNotNull(response.headers[HttpHeaders.XCorrelationId]?.let(CorrelationId::parse))
    }
}
