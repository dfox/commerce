package io.dfox.commerce.infrastructure.search.opensearch

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.dfox.commerce.infrastructure.search.SearchCursor
import io.dfox.commerce.infrastructure.search.SearchDocument
import io.dfox.commerce.infrastructure.search.SearchIndex
import io.dfox.commerce.infrastructure.search.SearchPage
import io.dfox.commerce.infrastructure.search.SearchText
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * An index on OpenSearch. Each document keeps its keywords and words as [SearchText] made them,
 * as keyword fields, which OpenSearch compares as they are, without analysing them, so a query
 * finds what it would find in memory. Matching is by prefix, and each order is a keyword field
 * under `sorts`, which OpenSearch sorts by its bytes.
 *
 * A document is written with its version as an external version, `external_gte`, so OpenSearch
 * itself refuses one older than it has, and a refusal is what was meant to happen. Writes wait for
 * the index to refresh, so a search straight after sees them.
 *
 * The index is made the first time it's used, with a mapping that refuses any field it doesn't
 * list. Its orders are added to the mapping each time, so a new one can be added, though the
 * documents written before it have no key for it until the index is rebuilt.
 */
class OpenSearchIndex(
    config: OpenSearchConfig,
    override val sorts: Set<String>
) : SearchIndex, AutoCloseable {

    private val base = config.url.trimEnd('/') + "/" + config.index

    private val client = HttpClient.newHttpClient()

    private val json = jacksonObjectMapper()

    private val creating = Mutex()

    // Only touched under the lock, once the index is known to exist
    private var created = false

    override suspend fun putAll(documents: Collection<SearchDocument>) {
        documents.forEach { document ->
            if (document.sortKeys.keys != sorts) {
                throw IllegalArgumentException("${document.id} has sort keys for ${document.sortKeys.keys}, not $sorts")
            }
        }
        if (documents.isEmpty()) {
            return
        }
        ensureCreated()
        // The bulk API takes a line saying what to do, then the document, for each one
        val body = documents.joinToString(separator = "\n", postfix = "\n") { document ->
            val action = json.createObjectNode().set<JsonNode>(
                "index",
                json.createObjectNode()
                    .put("_id", document.id)
                    .put("version", document.version)
                    .put("version_type", "external_gte")
            )
            json.writeValueAsString(action) + "\n" + json.writeValueAsString(sourceOf(document))
        }
        val response = send("POST", "/_bulk?refresh=wait_for", body, contentType = "application/x-ndjson")
        val failed = response.path("items").mapNotNull { item -> item.path("index").path("error").takeUnless { it.isMissingNode } }
            .filterNot { error -> error.path("type").asText() == VERSION_CONFLICT }
        if (failed.isNotEmpty()) {
            throw IllegalStateException("OpenSearch refused documents: $failed")
        }
    }

    override suspend fun find(text: String, sort: String, after: SearchCursor?, limit: Int): SearchPage {
        if (sort !in sorts) {
            throw IllegalArgumentException("Not one of the index's sorts: $sort")
        }
        if (limit < 1) {
            throw IllegalArgumentException("A page must hold at least one document, not $limit")
        }
        ensureCreated()
        val search = json.createObjectNode()
            .put("size", limit + 1)
            .put("_source", false)
            .set<ObjectNode>("query", queryOf(text))
            .set<ObjectNode>("sort", json.createArrayNode().add(ascending("sorts.$sort")).add(ascending("id")))
        after?.let { search.set<ObjectNode>("search_after", json.createArrayNode().add(it.sortKey).add(it.id)) }
        val hits = send("POST", "/_search", json.writeValueAsString(search)).path("hits").path("hits")
            .map { hit -> SearchCursor(sortKey = hit.path("sort")[0].asText(), id = hit.path("sort")[1].asText()) }
        return if (hits.size > limit) {
            SearchPage(hits.take(limit).map { it.id }, hits[limit - 1])
        }
        else {
            SearchPage(hits.map { it.id }, null)
        }
    }

    override suspend fun isEmpty(): Boolean {
        ensureCreated()
        return send("GET", "/_count", body = null).path("count").asLong() == 0L
    }

    override fun close() = client.close()

    /**
     * Matches every document for blank [text]. Otherwise a document matches if [text] starts one
     * of its keywords, or each of its words starts one of the document's words. A query with no
     * words matches by keyword alone, since a bool query with no clauses would match everything.
     */
    private fun queryOf(text: String): ObjectNode {
        val query = SearchText.normalize(text)
        if (query.isEmpty()) {
            return json.createObjectNode().set("match_all", json.createObjectNode())
        }
        val should = json.createArrayNode().add(prefix("keywords", query))
        val words = SearchText.words(text)
        if (words.isNotEmpty()) {
            val must = json.createArrayNode().apply { words.forEach { word -> add(prefix("words", word)) } }
            should.add(json.createObjectNode().set<JsonNode>("bool", json.createObjectNode().set("must", must)))
        }
        return json.createObjectNode().set(
            "bool",
            json.createObjectNode().put("minimum_should_match", 1).set("should", should)
        )
    }

    private fun prefix(field: String, value: String): ObjectNode =
        json.createObjectNode().set("prefix", json.createObjectNode().put(field, value))

    private fun ascending(field: String): ObjectNode = json.createObjectNode().put(field, "asc")

    /** What OpenSearch keeps of [document]: only what's searched and sorted by */
    private fun sourceOf(document: SearchDocument): ObjectNode =
        json.createObjectNode()
            .put("id", document.id)
            .set<ObjectNode>("keywords", json.valueToTree(document.keywords.map(SearchText::normalize)))
            .set<ObjectNode>("words", json.valueToTree(document.text.flatMap(SearchText::words).toSet()))
            .set("sorts", json.valueToTree(document.sortKeys))

    /** Makes the index if it doesn't exist yet, and adds any order its mapping doesn't have */
    private suspend fun ensureCreated() {
        creating.withLock {
            if (created) {
                return
            }
            val keyword = json.createObjectNode().put("type", "keyword")
            val sortFields = json.createObjectNode().apply { sorts.forEach { sort -> set<JsonNode>(sort, keyword) } }
            val properties = json.createObjectNode()
                .set<ObjectNode>("id", keyword)
                .set<ObjectNode>("keywords", keyword)
                .set<ObjectNode>("words", keyword)
                .set<ObjectNode>("sorts", json.createObjectNode().set("properties", sortFields))
            val index = json.createObjectNode()
                // One copy is enough, since the index can be built again from the topic
                .set<ObjectNode>("settings", json.createObjectNode().put("number_of_shards", 1).put("number_of_replicas", 0))
                .set<ObjectNode>("mappings", json.createObjectNode().put("dynamic", "strict").set("properties", properties))
            val response = request("PUT", "", json.writeValueAsString(index))
            if (response.statusCode() !in 200..299 && errorType(response) != ALREADY_EXISTS) {
                throw IllegalStateException("OpenSearch couldn't make $base: ${response.body()}")
            }
            val _ = send("PUT", "/_mapping", json.writeValueAsString(json.createObjectNode().set<ObjectNode>("properties", properties)))
            created = true
        }
    }

    /** [path]'s answer as JSON, or an exception saying what OpenSearch said if it refused */
    private suspend fun send(
        method: String,
        path: String,
        body: String?,
        contentType: String = "application/json"
    ): JsonNode {
        val response = request(method, path, body, contentType)
        if (response.statusCode() !in 200..299) {
            throw IllegalStateException("OpenSearch answered $method $base$path with ${response.statusCode()}: ${response.body()}")
        }
        return json.readTree(response.body())
    }

    private suspend fun request(
        method: String,
        path: String,
        body: String?,
        contentType: String = "application/json"
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create(base + path))
            .header("Content-Type", contentType)
            .method(method, body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody())
            .build()
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await()
    }

    private fun errorType(response: HttpResponse<String>): String? =
        runCatching { json.readTree(response.body()).path("error").path("type").asText() }.getOrNull()

    private companion object {
        /** What OpenSearch says when a document's version is older than the one it has */
        const val VERSION_CONFLICT = "version_conflict_engine_exception"

        const val ALREADY_EXISTS = "resource_already_exists_exception"
    }
}
