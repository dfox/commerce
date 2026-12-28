package io.dfox.commerce.shoppers

import com.github.michaelbull.result.getError
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.defaultRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** How the shop's answers are read and recorded, from a stand-in server that answers at once */
class ShopTest {

    // Answers every request with a success that isn't the shop's JSON, as a balancer's error page is
    private val server = HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
        createContext("/") { exchange ->
            val body = "<html>Bad gateway</html>".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
            exchange.close()
        }
        start()
    }

    private val client = HttpClient(Java) {
        expectSuccess = false
        defaultRequest { url("http://localhost:${server.address.port}/") }
    }

    private val stats = Stats()

    @AfterTest
    fun closeServer() {
        client.close()
        server.stop(0)
    }

    /** How the requests to [route] went over the run */
    private fun timesOf(route: String): RouteTimes = stats.run().single { it.route == route }

    @Test
    fun `an answer that can't be read is a refusal, recorded once with its status`() = runBlocking {
        val refusal = Shop(client, stats).findSalesSummary().getError()

        assertEquals(Refusal(200, "Unreadable: JsonParseException"), refusal)
        assertEquals(mapOf(200 to 1), timesOf("GET /admin/sales/summary").statuses)
    }

    @Test
    fun `an admin's request is timed from when its token is ready`() = runBlocking {
        // As when Keycloak is slow to give the admin a new token. It's far longer than a request, even the
        // JVM's first on a slow CI runner, so only the token's time leaking in could reach it
        val tokenDelay = 3.seconds
        val slowToken: suspend () -> String = {
            delay(tokenDelay)
            "token"
        }

        val _ = Shop(client, stats, token = slowToken).findSalesSummary()

        val took = timesOf("GET /admin/sales/summary").max
        assertTrue(took < tokenDelay, "Took $took")
    }
}
