package io.dfox.commerce.infrastructure.search.opensearch

import io.dfox.commerce.infrastructure.search.SearchDocument
import io.dfox.commerce.infrastructure.search.SearchIndex
import io.dfox.commerce.infrastructure.search.SearchIndexContract
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.test.assertEquals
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
        first.put(SearchDocument("1", version = 2, emptyList(), mapOf(Locale.ENGLISH to listOf("Floor lamp")), mapOf(BY_NAME to "a", BY_PRICE to "a")))

        // As after a restart, with the index already there
        val again = openSearch(setOf(BY_NAME, BY_PRICE), name)
        again.put(SearchDocument("1", version = 1, emptyList(), mapOf(Locale.ENGLISH to listOf("Desk lamp")), mapOf(BY_NAME to "a", BY_PRICE to "a")))
        again.refresh()

        assertEquals(listOf("1"), again.find("floor", BY_NAME, after = null, limit = 10).ids)
        assertEquals(emptyList(), again.find("desk", BY_NAME, after = null, limit = 10).ids)
    }

    @Test
    fun `sort keys can hold characters below a space`() = runBlocking {
        val index = index(setOf(BY_NAME, BY_PRICE))
        index.putAll(
            listOf(
                SearchDocument("1", version = 0, emptyList(), emptyMap(), mapOf(BY_NAME to "lamp shade\u0001B", BY_PRICE to "1")),
                SearchDocument("2", version = 0, emptyList(), emptyMap(), mapOf(BY_NAME to "lamp\u0001A", BY_PRICE to "2"))
            )
        )
        index.refresh()

        assertEquals(listOf("2", "1"), index.find("", BY_NAME, after = null, limit = 10).ids)
    }

    @Test
    fun `text in a language the index does not know is matched by the start of its words alone`() = runBlocking {
        val index = index(setOf(BY_NAME, BY_PRICE))
        index.put(SearchDocument("1", version = 0, emptyList(), mapOf(Locale.FRENCH to listOf("Lampe de bureau")), mapOf(BY_NAME to "a", BY_PRICE to "a")))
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
            index.put(SearchDocument("1", version = 0, emptyList(), emptyMap(), mapOf(BY_NAME to tooLong, BY_PRICE to "a")))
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
    fun `an answer OpenSearch gives as an error fails the request`() = runBlocking {
        val name = "test-${Uuid.random()}"
        val index = openSearch(setOf(BY_NAME, BY_PRICE), name)
        val _ = index.find("", BY_NAME, after = null, limit = 10)
        // Deleted behind the index's back, which has already made it, so it doesn't make it again
        val deleted = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create("${OpenSearchTestServer.url}/$name")).DELETE().build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(200, deleted.statusCode())

        val error = assertFailsWith<IllegalStateException> { index.find("", BY_NAME, after = null, limit = 10) }

        assertTrue(error.message.orEmpty().startsWith("OpenSearch answered POST"), error.message)
    }

    private fun openSearch(sorts: Set<String>, name: String) =
        OpenSearchIndex(OpenSearchConfig(OpenSearchTestServer.url, index = name), sorts).also { indexes.add(it) }
}
