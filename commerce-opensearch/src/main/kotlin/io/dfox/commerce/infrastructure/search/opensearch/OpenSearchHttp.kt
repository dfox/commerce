package io.dfox.commerce.infrastructure.search.opensearch

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import kotlinx.coroutines.future.await
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * Requests to one index on OpenSearch, over its REST API, which each index here shares, so every
 * request it makes is plain to see.
 *
 * @property base the index's address, such as `http://localhost:9200/commerce-products-2`
 * @param json what reads OpenSearch's answers
 */
internal class OpenSearchHttp(val base: String, private val json: ObjectMapper) : AutoCloseable {

    private val client = HttpClient.newHttpClient()

    /**
     * Sends a request and reads its answer, which must be a success.
     *
     * @param method the HTTP method
     * @param path the path under the index, such as `/_bulk`
     * @param body the body, or null for none
     * @param contentType the body's type
     * @return the answer as JSON
     * @throws IllegalStateException if OpenSearch refused it, saying what OpenSearch said
     */
    suspend fun send(method: String, path: String, body: String?, contentType: String = "application/json"): JsonNode {
        val response = request(method, path, body, contentType)
        if (response.statusCode() !in 200..299) {
            throw IllegalStateException("OpenSearch answered $method $base$path with ${response.statusCode()}: ${response.body()}")
        }
        return json.readTree(response.body())
    }

    /**
     * Makes the index with [settings] and [properties], or adds any property its mapping doesn't
     * have if it's there already.
     *
     * @param settings the index's settings, which only a new index takes
     * @param properties its mapping's properties
     * @throws IllegalStateException if OpenSearch couldn't make it, saying why
     */
    suspend fun create(settings: JsonNode, properties: JsonNode) {
        val index = json.createObjectNode()
            .set<ObjectNode>("settings", settings)
            .set<ObjectNode>("mappings", json.createObjectNode().put("dynamic", "strict").set<ObjectNode>("properties", properties))
        val response = request("PUT", "", json.writeValueAsString(index))
        if (response.statusCode() !in 200..299 && errorType(response) != ALREADY_EXISTS) {
            throw IllegalStateException("OpenSearch couldn't make $base: ${response.body()}")
        }
        val _ = send("PUT", "/_mapping", json.writeValueAsString(json.createObjectNode().set<JsonNode>("properties", properties)))
    }

    /**
     * Says whether the index is there.
     *
     * @return true if it is, and false if OpenSearch says there's no such index
     * @throws IllegalStateException if OpenSearch answered with anything else, such as when it's too
     * busy, saying what it answered
     */
    suspend fun exists(): Boolean =
        when (val status = request("HEAD", "", body = null).statusCode()) {
            200 -> true
            404 -> false
            else -> throw IllegalStateException("OpenSearch answered HEAD $base with $status")
        }

    /**
     * Says whether the index's mapping holds a mark, in its `_meta`, which no query reads.
     *
     * @param mark the mark's name
     * @return true if it's there
     */
    suspend fun hasMark(mark: String): Boolean =
        send("GET", "/_mapping", body = null).elements().asSequence()
            .any { index -> index.path("mappings").path("_meta").path(mark).asBoolean(false) }

    /**
     * The index's mapping, as OpenSearch gives it.
     *
     * @return the mapping, or null if the index isn't there
     */
    suspend fun mapping(): JsonNode? =
        if (exists()) {
            send("GET", "/_mapping", body = null).elements().asSequence().firstOrNull()?.path("mappings")
        }
        else {
            null
        }

    /**
     * Writes a mark to the mapping's `_meta`, or takes it away.
     *
     * @param mark the mark's name
     * @param on whether the mark is there, which is true unless it's being taken away
     */
    suspend fun mark(mark: String, on: Boolean = true) {
        val meta = json.createObjectNode().set<JsonNode>("_meta", json.createObjectNode().put(mark, on))
        val _ = send("PUT", "/_mapping", json.writeValueAsString(meta))
    }

    /** Closes the HTTP client */
    override fun close() = client.close()

    /** [path]'s answer, whatever its status */
    private suspend fun request(method: String, path: String, body: String?, contentType: String = "application/json"): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create(base + path))
            .header("Content-Type", contentType)
            .method(method, body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody())
            .build()
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await()
    }

    /** The type of error OpenSearch answered with, or null if it didn't say */
    private fun errorType(response: HttpResponse<String>): String? =
        runCatching { json.readTree(response.body()).path("error").path("type").asText() }.getOrNull()

    private companion object {
        const val ALREADY_EXISTS = "resource_already_exists_exception"
    }
}
