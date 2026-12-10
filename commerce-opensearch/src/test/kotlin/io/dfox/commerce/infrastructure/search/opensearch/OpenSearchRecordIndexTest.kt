package io.dfox.commerce.infrastructure.search.opensearch

import io.dfox.commerce.infrastructure.search.RecordDocument
import io.dfox.commerce.infrastructure.search.RecordIndex
import io.dfox.commerce.infrastructure.search.RecordIndexContract
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** The index of records on a real OpenSearch, held to the contract every record index must keep */
class OpenSearchRecordIndexTest : RecordIndexContract() {

    private val indexes = mutableListOf<OpenSearchRecordIndex>()

    // Each test has an index of its own, so tests never see each other's records
    override fun index(): RecordIndex = OpenSearchTestServer.recordIndex().also { indexes += it }

    @AfterTest
    fun closeIndexes() = indexes.forEach { it.close() }

    private fun record(id: String) =
        RecordDocument(
            id = id,
            log = "carts",
            key = "cart-1",
            type = "CartItemAdded",
            level = "INFO",
            writtenAt = Instant.parse("2026-01-01T12:00:00Z"),
            correlationId = "request-1",
            actor = null,
            via = null,
            details = """{"type":"CartItemAdded"}"""
        )

    @Test
    fun `an index that's there gains the fields it's missing when a server starts using it`() = runBlocking {
        val name = "test-records-${Uuid.random()}"
        // As before a deploy that adds fields, with only the ID in the mapping
        HttpClient.newHttpClient().use { client ->
            val made = client.send(
                HttpRequest.newBuilder(URI.create("${OpenSearchTestServer.url}/$name"))
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString("""{"mappings":{"dynamic":"strict","properties":{"id":{"type":"keyword"}}}}"""))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(200, made.statusCode(), made.body())
        }
        val index = OpenSearchRecordIndex(OpenSearchConfig(OpenSearchTestServer.url, records = name)).also { indexes += it }

        index.putAll(listOf(record("carts/1")))
        index.refresh()

        assertEquals(listOf("carts/1"), index.findByCorrelationId("request-1", after = null, limit = 10).records.map { it.id })
    }

    @Test
    fun `an index that OpenSearch loses is made again with its own mapping, and isn't built`() = runBlocking {
        val name = "test-records-${Uuid.random()}"
        val index = OpenSearchRecordIndex(OpenSearchConfig(OpenSearchTestServer.url, records = name)).also { indexes += it }
        index.putAll(listOf(record("carts/1")))
        index.markBuilt()

        // As when OpenSearch restarts without its storage while the server runs
        HttpClient.newHttpClient().use { client ->
            val deleted = client.send(
                HttpRequest.newBuilder(URI.create("${OpenSearchTestServer.url}/$name")).DELETE().build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(200, deleted.statusCode(), deleted.body())
        }
        index.putAll(listOf(record("carts/2")))
        index.refresh()

        // A guessed mapping would make the ID text, which can't be sorted on, so finding would fail
        assertEquals(listOf("carts/2"), index.findByCorrelationId("request-1", after = null, limit = 10).records.map { it.id })
        assertFalse(index.isBuilt())
    }
}
