package io.dfox.commerce.infrastructure.search

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What every [SearchIndex] must do, whether it's in memory or on a server, so that a test that
 * uses the index in memory holds for the real one
 */
abstract class SearchIndexContract {

    /** A new, empty index with the sorts [BY_NAME] and [BY_PRICE] */
    protected abstract fun index(sorts: Set<String>): SearchIndex

    private val index by lazy { index(setOf(BY_NAME, BY_PRICE)) }

    @Test
    fun testFindsADocumentByTheStartOfAWordIgnoringCaseAndAccents() = runBlocking {
        index.put(document("1", text = listOf("Lámpara de mesa")))

        assertEquals(listOf("1"), find("LAMP"))
        assertEquals(listOf("1"), find("mesa"))
        assertEquals(emptyList(), find("ampara"))
    }

    @Test
    fun testEachWordOfTheQueryMustStartAWordOfTheText() = runBlocking {
        index.put(document("1", text = listOf("Desk lamp")))

        assertEquals(listOf("1"), find("la de"))
        assertEquals(emptyList(), find("desk chair"))
    }

    @Test
    fun testTheWordsCanComeFromAnyOfADocumentsTexts() = runBlocking {
        index.put(document("1", text = listOf("Desk lamp", "Lámpara de escritorio")))

        assertEquals(listOf("1"), find("desk lámpara"))
    }

    @Test
    fun testAKeywordMatchesWhenTheWholeQueryStartsIt() = runBlocking {
        index.put(document("1", keywords = listOf("LAMP-001"), text = listOf("Desk lamp")))

        assertEquals(listOf("1"), find("lamp-00"))
        assertEquals(emptyList(), find("001"))
        assertEquals(emptyList(), find("amp-001"))
    }

    @Test
    fun testABlankQueryFindsEveryDocument() = runBlocking {
        index.putAll(listOf(document("1"), document("2")))

        assertEquals(listOf("1", "2"), find(""))
        assertEquals(listOf("1", "2"), find("  "))
    }

    @Test
    fun testAQueryWithNoWordsOnlyMatchesKeywords() = runBlocking {
        index.putAll(listOf(document("1", keywords = listOf("-X")), document("2", text = listOf("anything"))))

        assertEquals(listOf("1"), find("-"))
    }

    @Test
    fun testListsInTheOrderOfTheSortItsAskedForComparingBytesAndThenIds() = runBlocking {
        index.putAll(
            listOf(
                document("1", sortKeys = mapOf(BY_NAME to "b", BY_PRICE to "1")),
                document("2", sortKeys = mapOf(BY_NAME to "é", BY_PRICE to "3")),
                document("3", sortKeys = mapOf(BY_NAME to "a", BY_PRICE to "2")),
                document("4", sortKeys = mapOf(BY_NAME to "Z", BY_PRICE to "2"))
            )
        )

        assertEquals(listOf("4", "3", "1", "2"), find("", sort = BY_NAME))
        assertEquals(listOf("1", "3", "4", "2"), find("", sort = BY_PRICE))
    }

    @Test
    fun testReadsAPageAtATimeFromAfterTheLastOnesPlace() = runBlocking {
        index.putAll((1..5).map { document("$it", text = listOf("lamp")) } + document("6", text = listOf("chair")))

        val first = index.find("lamp", BY_NAME, after = null, limit = 2)
        val second = index.find("lamp", BY_NAME, first.next, limit = 2)
        val last = index.find("lamp", BY_NAME, second.next, limit = 2)

        assertEquals(listOf("1", "2"), first.ids)
        assertEquals(SearchCursor("key 2", "2"), first.next)
        assertEquals(listOf("3", "4"), second.ids)
        assertEquals(listOf("5"), last.ids)
        assertNull(last.next)
    }

    @Test
    fun testAPageThatHoldsTheLastMatchExactlyHasNoNext() = runBlocking {
        index.putAll(listOf(document("1"), document("2")))

        assertNull(index.find("", BY_NAME, after = null, limit = 2).next)
    }

    @Test
    fun testALaterVersionReplacesADocumentAndMovesItInTheOrder() = runBlocking {
        index.putAll(listOf(document("1", text = listOf("Desk lamp")), document("2")))

        index.put(document("1", version = 1, text = listOf("Floor lamp"), sortKeys = keys("key 3")))

        assertEquals(emptyList(), find("desk"))
        assertEquals(listOf("1"), find("floor"))
        assertEquals(listOf("2", "1"), find(""))
    }

    @Test
    fun testAnEarlierVersionIsPassedOver() = runBlocking {
        index.put(document("1", version = 2, text = listOf("Floor lamp")))

        index.put(document("1", version = 1, text = listOf("Desk lamp")))

        assertEquals(listOf("1"), find("floor"))
        assertEquals(emptyList(), find("desk"))
    }

    @Test
    fun testTheSameVersionIsWrittenAgainSoARebuildCanRewriteIt() = runBlocking {
        index.put(document("1", version = 1, text = listOf("Desk lamp")))

        index.put(document("1", version = 1, text = listOf("Floor lamp")))

        assertEquals(listOf("1"), find("floor"))
        assertEquals(emptyList(), find("desk"))
    }

    @Test
    fun testIsEmptyUntilADocumentIsPut() = runBlocking {
        assertTrue(index.isEmpty())

        index.put(document("1"))

        assertFalse(index.isEmpty())
    }

    @Test
    fun testADocumentWithoutAKeyForEachSortIsRefused() = runBlocking {
        val _ = assertFailsWith<IllegalArgumentException> {
            index.put(document("1", sortKeys = mapOf(BY_NAME to "a")))
        }
        assertTrue(index.isEmpty())
    }

    @Test
    fun testASortTheIndexDoesNotHaveIsRefused() = runBlocking {
        val _ = assertFailsWith<IllegalArgumentException> {
            index.find("", sort = "by-colour", after = null, limit = 10)
        }
    }

    private suspend fun find(text: String, sort: String = BY_NAME): List<String> =
        index.find(text, sort, after = null, limit = 10).ids

    // Keys that put documents in the order of their IDs, in both sorts, unless they're given
    private fun document(
        id: String,
        version: Long = 0,
        keywords: List<String> = emptyList(),
        text: List<String> = emptyList(),
        sortKeys: Map<String, String> = keys("key $id")
    ) = SearchDocument(id, version, keywords, text, sortKeys)

    private fun keys(key: String) = mapOf(BY_NAME to key, BY_PRICE to key)

    protected companion object {
        const val BY_NAME = "by-name"
        const val BY_PRICE = "by-price"
    }
}
