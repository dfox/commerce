package io.dfox.commerce.infrastructure.cluster

import kotlinx.coroutines.future.await
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * Reaches other nodes over HTTP, at "/internal/" followed by the request's path. The answer is in
 * the status: 200 when it was done, 409 when it was refused, and 421 when the node doesn't own
 * what it was asked about.
 */
class HttpNodeTransport : NodeTransport {

    private val client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT.toJavaDuration()).build()

    override suspend fun post(address: String, path: String, body: ByteArray): NodeAnswer? {
        val request = HttpRequest.newBuilder(URI.create("$address/internal/$path"))
            .timeout(REQUEST_TIMEOUT.toJavaDuration())
            .header("Content-Type", "application/octet-stream")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build()
        val response = try {
            client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).await()
        } catch (_: IOException) {
            return null
        }
        return when (response.statusCode()) {
            200 -> NodeAnswer.Done(response.body())
            409 -> NodeAnswer.Refused(response.body())
            421 -> NodeAnswer.NotOwner
            else -> throw IllegalStateException("$address answered $path with ${response.statusCode()}")
        }
    }

    private companion object {
        val CONNECT_TIMEOUT = 2.seconds

        // Long enough for a save, which waits for the owner's projection
        val REQUEST_TIMEOUT = 30.seconds
    }
}
