package io.dfox.commerce.infrastructure.search.opensearch

import io.dfox.commerce.infrastructure.search.SearchDocument
import io.dfox.commerce.infrastructure.search.SearchIndex
import io.dfox.commerce.infrastructure.search.SearchIndexContract
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.uuid.Uuid

/** The index on a real OpenSearch, held to the contract every index must keep */
class OpenSearchIndexTest : SearchIndexContract() {

    private val indexes = mutableListOf<OpenSearchIndex>()

    // Each test has an index of its own, so tests never see each other's documents
    override fun index(sorts: Set<String>): SearchIndex = openSearch(sorts, "test-${Uuid.random()}")

    @AfterTest
    fun closeIndexes() = indexes.forEach { it.close() }

    @Test
    fun `an index made again finds what was put and keeps its versions`() = runBlocking {
        val name = "test-${Uuid.random()}"
        val first = openSearch(setOf(BY_NAME, BY_PRICE), name)
        val _ = first.put(SearchDocument("1", versions = mapOf("product" to 2L), emptyList(), mapOf(Locale.ENGLISH to listOf("Floor lamp")), mapOf(BY_NAME to "a", BY_PRICE to "a")))

        // As after a restart, with the index already there
        val again = openSearch(setOf(BY_NAME, BY_PRICE), name)
        val _ = again.put(SearchDocument("1", versions = mapOf("product" to 1L), emptyList(), mapOf(Locale.ENGLISH to listOf("Desk lamp")), mapOf(BY_NAME to "a", BY_PRICE to "a")))
        again.refresh()

        assertEquals(listOf("1"), again.find("floor", BY_NAME, after = null, limit = 10).ids)
        assertEquals(emptyList(), again.find("desk", BY_NAME, after = null, limit = 10).ids)
    }

    @Test
    fun `an index that's there gains a new order when a server starts using it, and isn't built any more`() = runBlocking {
        val name = "test-${Uuid.random()}"
        val first = openSearch(setOf(BY_NAME), name)
        val _ = first.put(lamp("1", mapOf(BY_NAME to "a")))
        first.markBuilt()

        // As after a deploy that adds an order, with the index already there
        val again = openSearch(setOf(BY_NAME, BY_PRICE), name)
        val _ = again.put(lamp("2", mapOf(BY_NAME to "b", BY_PRICE to "a")))
        again.refresh()

        assertEquals(listOf("2", "1"), again.find("", BY_PRICE, after = null, limit = 10).ids)
        // The first document has no key for the new order until the index is built again
        assertFalse(again.isBuilt())
    }

    @Test
    fun `an index that's there with every order stays built when a server starts using it`() = runBlocking {
        val name = "test-${Uuid.random()}"
        openSearch(setOf(BY_NAME, BY_PRICE), name).markBuilt()

        assertTrue(openSearch(setOf(BY_NAME, BY_PRICE), name).isBuilt())
    }

    @Test
    fun `an index that OpenSearch loses is made again with its own mapping, and isn't built`() = runBlocking {
        val name = "test-${Uuid.random()}"
        val index = openSearch(setOf(BY_NAME, BY_PRICE), name)
        val _ = index.put(lamp("1", mapOf(BY_NAME to "a", BY_PRICE to "a")))
        index.markBuilt()

        // As when OpenSearch restarts without its storage while the server runs
        assertEquals(200, sendToOpenSearch("DELETE", "/$name").statusCode())
        val _ = index.put(lamp("2", mapOf(BY_NAME to "b", BY_PRICE to "b")))
        index.refresh()

        // A guessed mapping would make the sort keys text, which can't be sorted on, so finding would fail
        assertEquals(listOf("2"), index.find("", BY_NAME, after = null, limit = 10).ids)
        assertFalse(index.isBuilt())
    }

    @Test
    fun `sort keys can hold characters below a space`() = runBlocking {
        val index = index(setOf(BY_NAME, BY_PRICE))
        val _ = index.putAll(
            listOf(
                SearchDocument("1", versions = mapOf("product" to 0L), emptyList(), emptyMap(), mapOf(BY_NAME to "lamp shade\u0001B", BY_PRICE to "1")),
                SearchDocument("2", versions = mapOf("product" to 0L), emptyList(), emptyMap(), mapOf(BY_NAME to "lamp\u0001A", BY_PRICE to "2"))
            )
        )
        index.refresh()

        assertEquals(listOf("2", "1"), index.find("", BY_NAME, after = null, limit = 10).ids)
    }

    @Test
    fun `text in a language the index does not know is matched by the start of its words alone`() = runBlocking {
        val index = index(setOf(BY_NAME, BY_PRICE))
        val _ = index.put(SearchDocument("1", versions = mapOf("product" to 0L), emptyList(), mapOf(Locale.FRENCH to listOf("Lampe de bureau")), mapOf(BY_NAME to "a", BY_PRICE to "a")))
        index.refresh()

        assertEquals(listOf("1"), index.find("bur", BY_NAME, after = null, limit = 10).ids)
        // French has no stemmer here, so a plural only matches a word that starts with it
        assertEquals(emptyList(), index.find("lampes", BY_NAME, after = null, limit = 10).ids)
    }

    @Test
    fun `a document OpenSearch refuses fails the write`() = runBlocking {
        val index = index(setOf(BY_NAME, BY_PRICE))
        // Longer than a keyword can be, which OpenSearch refuses for that document alone
        val tooLong = "a".repeat(40_000)

        val error = assertFailsWith<IllegalStateException> {
            val _ = index.put(SearchDocument("1", versions = mapOf("product" to 0L), emptyList(), emptyMap(), mapOf(BY_NAME to tooLong, BY_PRICE to "a")))
        }

        assertTrue(error.message.orEmpty().startsWith("OpenSearch refused documents"), error.message)
    }

    @Test
    fun `an index OpenSearch won't make fails the request that needs it`() = runBlocking {
        // An index's name can't have capitals
        val index = openSearch(setOf(BY_NAME, BY_PRICE), "Test-${Uuid.random()}")

        val error = assertFailsWith<IllegalStateException> { index.find("", BY_NAME, after = null, limit = 10) }

        assertTrue(error.message.orEmpty().startsWith("OpenSearch couldn't make"), error.message)
    }

    @Test
    fun `an OpenSearch too busy to say whether the index is there fails the request with what it answered`() = runBlocking {
        // A stand-in for an OpenSearch that takes everything with an empty answer until it's busy, which a
        // real one can't be made to be on cue
        var busy = false
        val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/") { exchange ->
            if (busy) {
                exchange.sendResponseHeaders(503, -1)
            }
            else {
                val body = "{}".toByteArray()
                exchange.sendResponseHeaders(200, if (exchange.requestMethod == "HEAD") -1 else body.size.toLong())
                if (exchange.requestMethod != "HEAD") {
                    exchange.responseBody.use { it.write(body) }
                }
            }
            exchange.close()
        }
        server.start()
        try {
            val index = OpenSearchIndex(OpenSearchConfig("http://localhost:${server.address.port}", index = "busy"), setOf(BY_NAME)).also { indexes.add(it) }
            // The first use makes the index without asking whether it's there
            val _ = index.find("", BY_NAME, after = null, limit = 10)
            busy = true

            val error = assertFailsWith<IllegalStateException> { index.find("", BY_NAME, after = null, limit = 10) }

            assertEquals("OpenSearch answered HEAD http://localhost:${server.address.port}/busy with 503", error.message)
        }
        finally {
            server.stop(0)
        }
    }

    @Test
    fun `an answer OpenSearch gives as an error fails the request`() = runBlocking {
        val name = "test-${Uuid.random()}"
        val index = openSearch(setOf(BY_NAME, BY_PRICE), name)
        val _ = index.find("", BY_NAME, after = null, limit = 10)
        // A closed index is still there, so it isn't made again, but OpenSearch refuses to search it
        assertEquals(200, sendToOpenSearch("POST", "/$name/_close").statusCode())

        val error = assertFailsWith<IllegalStateException> { index.find("", BY_NAME, after = null, limit = 10) }

        assertTrue(error.message.orEmpty().startsWith("OpenSearch answered POST"), error.message)
    }

    /** A document named "Floor lamp", with [sortKeys] */
    private fun lamp(id: String, sortKeys: Map<String, String>) =
        SearchDocument(id = id, versions = mapOf("product" to 0L), keywords = emptyList(), text = mapOf(Locale.ENGLISH to listOf("Floor lamp")), sortKeys = sortKeys)

    /** Sends a request to OpenSearch behind the index's back */
    private fun sendToOpenSearch(method: String, path: String): HttpResponse<String> =
        HttpClient.newHttpClient().use { client ->
            client.send(
                HttpRequest.newBuilder(URI.create(OpenSearchTestServer.url + path)).method(method, HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString()
            )
        }

    private fun openSearch(sorts: Set<String>, name: String) =
        OpenSearchIndex(OpenSearchConfig(OpenSearchTestServer.url, index = name), sorts).also { indexes.add(it) }
}
