package io.dfox.commerce.infrastructure.cluster

import kotlinx.coroutines.future.await
import java.io.IOException
import java.net.ConnectException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * Passes a request that arrived at this node to another, at the same path, as [OwnerForwarding]
 * does with a write about a key the other node owns. Unlike [HttpNodeTransport], it goes to the
 * public routes, so the other node handles it exactly as it would a request from the balancer.
 * [requestTimeout] is how long it waits for an answer.
 */
class HttpRequestForwarder(private val requestTimeout: Duration = REQUEST_TIMEOUT) {

    private val client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT.toJavaDuration()).build()

    /**
     * [method] and [body] sent to [pathAndQuery] on the node at [address], with [headers], and
     * marked as [FORWARDED], so that the node handles it rather than forwarding it again
     */
    suspend fun forward(
        address: String,
        method: String,
        pathAndQuery: String,
        headers: Map<String, String>,
        body: ByteArray
    ): ForwardAnswer {
        val request = HttpRequest.newBuilder(URI.create("$address$pathAndQuery"))
            .timeout(requestTimeout.toJavaDuration())
            .method(method, HttpRequest.BodyPublishers.ofByteArray(body))
            .header(FORWARDED, "true")
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()
        val response = try {
            client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).await()
        } catch (_: ConnectException) {
            return ForwardAnswer.Unreachable
        } catch (_: HttpConnectTimeoutException) {
            return ForwardAnswer.Unreachable
        } catch (_: IOException) {
            // Such as a timeout, or a connection that closed after the request was sent
            return ForwardAnswer.AnswerLost
        }
        return ForwardAnswer.Answered(
            status = response.statusCode(),
            contentType = response.headers().firstValue("Content-Type").orElse(null),
            body = response.body()
        )
    }

    companion object {
        /** The header that marks a request as forwarded already */
        const val FORWARDED = "Commerce-Forwarded"

        private val CONNECT_TIMEOUT = 2.seconds

        // Long enough for a checkout's saves, which each wait for the owner's projection
        private val REQUEST_TIMEOUT = 30.seconds
    }
}
