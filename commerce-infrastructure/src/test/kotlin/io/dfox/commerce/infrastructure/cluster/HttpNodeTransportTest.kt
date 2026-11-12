package io.dfox.commerce.infrastructure.cluster

import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.routing.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** How a node answers another over HTTP, on a port the system picks */
class HttpNodeTransportTest {

    private val requests = NodeRequests(
        listOf(
            mapOf(
                "echo/things" to { body -> NodeAnswer.Done(body) },
                "refuse/things" to { body -> NodeAnswer.Refused(body) },
                "elsewhere/things" to { _ -> NodeAnswer.NotOwner },
                "slow/things" to { body ->
                    delay(5.seconds)
                    NodeAnswer.Done(body)
                }
            )
        )
    )

    private val server = embeddedServer(Netty, port = 0) { routing { nodeRoutes(requests) } }.start(wait = false)

    private val address = runBlocking { "http://localhost:${server.engine.resolvedConnectors().first().port}" }

    private val transport = HttpNodeTransport()

    @AfterTest
    fun stopServer() = server.stop(gracePeriodMillis = 0, timeoutMillis = 1000)

    @Test
    fun testEachAnswerComesBackAsItWasGiven() = runBlocking {
        val body = "a body".toByteArray()

        assertContentEquals(body, assertIs<NodeAnswer.Done>(transport.post(address, "echo/things", body)).body)
        assertContentEquals(body, assertIs<NodeAnswer.Refused>(transport.post(address, "refuse/things", body)).body)
        assertEquals(NodeAnswer.NotOwner, transport.post(address, "elsewhere/things", body))
    }

    @Test
    fun testANodeThatCantBeReachedHasNoAnswer() = runBlocking {
        server.stop(gracePeriodMillis = 0, timeoutMillis = 1000)

        assertNull(transport.post(address, "echo/things", ByteArray(0)))
    }

    @Test
    fun testARequestWhoseAnswerDoesntComeInTimeFailsRatherThanBeingAskedAgain() = runBlocking {
        // Only this test waits so little, since a fresh server's first answer can take longer
        val impatient = HttpNodeTransport(requestTimeout = 500.milliseconds)

        val _ = assertFailsWith<IllegalStateException> { impatient.post(address, "slow/things", ByteArray(0)) }
    }
}
