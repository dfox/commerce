package io.dfox.commerce.infrastructure.cluster

import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.doublereceive.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Two servers on ports the system picks: this node, which owns the stream "mine", and the owner,
 * which owns every other. Each key is its own stream, and each answers with its name and what it
 * was sent, so a test can see which handled a request.
 */
class OwnerForwardingTest {

    private val servers = TestServers()

    private val owners = StreamOwners(owning(), servers.store, self = "unused")

    // Which server handled each request, in order
    private val handled = CopyOnWriteArrayList<String>()

    private val owner = server("owner", owning("theirs", "slow"))

    private val ownerAddress = runBlocking { "http://localhost:${owner.engine.resolvedConnectors().first().port}" }

    private var here = server("here", owning("mine"))

    private val client = HttpClient.newHttpClient()

    @AfterTest
    fun stop() {
        here.stop(gracePeriodMillis = 0, timeoutMillis = 1000)
        owner.stop(gracePeriodMillis = 0, timeoutMillis = 1000)
        servers.close()
    }

    private fun owning(vararg streams: String) = object : Ownership {
        override fun owned(): Map<String, Long> = streams.associateWith { 1L }

        override suspend fun holds(stream: String, epoch: Long): Boolean = stream in streams
    }

    private fun server(name: String, ownership: Ownership, forwarder: HttpRequestForwarder = HttpRequestForwarder()) =
        embeddedServer(Netty, port = 0) {
            install(DoubleReceive)
            install(OwnerForwarding) {
                routes = listOf(KeyedRoute(HttpMethod.Post, "/thing/{id}/change"))
                this.ownership = ownership
                this.owners = this@OwnerForwardingTest.owners
                this.forwarder = forwarder
            }
            routing {
                post("/thing/{id}/change") {
                    handled.add(name)
                    if (call.parameters["id"] == "slow") {
                        delay(5.seconds)
                    }
                    val language = call.request.headers[HttpHeaders.AcceptLanguage]
                    call.respondText("$name ${call.receiveText()} $language ${call.request.queryParameters["q"]}", status = HttpStatusCode.Created)
                }
                get("/thing/{id}/change") {
                    handled.add(name)
                    call.respondText(name)
                }
            }
        }.start(wait = false)

    private suspend fun recordOwners(vararg streams: String) =
        streams.forEach { stream -> servers.store.write(StoreChanges().put(StreamOwners.OWNERS, stream, ownerAddress)) }

    private fun send(path: String, method: String = "POST", headers: Map<String, String> = emptyMap()): HttpResponse<String> {
        val port = runBlocking { here.engine.resolvedConnectors().first().port }
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .method(method, HttpRequest.BodyPublishers.ofString("a body"))
            .header(HttpHeaders.AcceptLanguage, "es")
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()
        return client.send(request, HttpResponse.BodyHandlers.ofString())
    }

    @Test
    fun testAChangeToAKeyAnotherNodeOwnsIsHandledThereAndItsAnswerPassedBack() = runBlocking {
        recordOwners("theirs")

        val response = send("/thing/theirs/change?q=x")

        assertEquals(201, response.statusCode())
        assertEquals("owner a body es x", response.body())
        assertEquals("text/plain; charset=UTF-8", response.headers().firstValue("Content-Type").orElse(null))
        assertEquals(listOf("owner"), handled)
    }

    @Test
    fun testAChangeToAKeyThisNodeOwnsIsHandledHere() = runBlocking {
        recordOwners("mine")

        assertEquals("here a body es null", send("/thing/mine/change").body())
        assertEquals(listOf("here"), handled)
    }

    @Test
    fun testARequestForwardedAlreadyIsHandledWhereItLands() = runBlocking {
        recordOwners("theirs")

        assertEquals("here a body es null", send("/thing/theirs/change", headers = mapOf(HttpRequestForwarder.FORWARDED to "true")).body())
        assertEquals(listOf("here"), handled)
    }

    @Test
    fun testARequestThatIsntAChangeIsHandledHere() = runBlocking {
        recordOwners("theirs")

        assertEquals("here", send("/thing/theirs/change", method = "GET").body())
        assertEquals(listOf("here"), handled)
    }

    @Test
    fun testAKeyWithNoOwnerRecordedIsHandledHere() = runBlocking {
        assertEquals("here a body es null", send("/thing/theirs/change").body())
        assertEquals(listOf("here"), handled)
    }

    @Test
    fun testAnOwnerThatCantBeReachedLeavesTheRequestToThisNodeWithItsBody() = runBlocking {
        recordOwners("theirs")
        owner.stop(gracePeriodMillis = 0, timeoutMillis = 1000)

        assertEquals("here a body es null", send("/thing/theirs/change").body())
        assertEquals(listOf("here"), handled)
    }

    @Test
    fun testARequestWhoseAnswerIsLostAnswers503AndIsntHandledAgainHere() = runBlocking {
        recordOwners("slow")
        here.stop(gracePeriodMillis = 0, timeoutMillis = 1000)
        here = server("here", owning("mine"), HttpRequestForwarder(requestTimeout = 500.milliseconds))

        assertEquals(503, send("/thing/slow/change").statusCode())
        assertEquals(listOf("owner"), handled)
    }
}
