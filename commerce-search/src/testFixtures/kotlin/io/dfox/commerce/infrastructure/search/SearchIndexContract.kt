package io.dfox.commerce.infrastructure.search

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What every [SearchIndex] must do, which each index's own test checks against its real server
 */
abstract class SearchIndexContract {

    /** A new, empty index with the sorts [BY_NAME] and [BY_PRICE] */
    protected abstract fun index(sorts: Set<String>): SearchIndex

    private val index by lazy { index(setOf(BY_NAME, BY_PRICE)) }

    @Test
    fun testFindsADocumentByTheStartOfAWordIgnoringCaseAndAccents() = runBlocking {
        put(document("1", text = listOf("Lámpara de mesa")))

        assertEquals(listOf("1"), find("LAMP"))
        assertEquals(listOf("1"), find("mesa"))
        assertEquals(emptyList(), find("ampara"))
    }

    @Test
    fun testEachWordOfTheQueryMustStartAWordOfTheText() = runBlocking {
        put(document("1", text = listOf("Desk lamp")))

        assertEquals(listOf("1"), find("la de"))
        assertEquals(emptyList(), find("desk chair"))
    }

    @Test
    fun testTheWordsCanComeFromAnyOfADocumentsTexts() = runBlocking {
        put(document("1", text = listOf("Desk lamp", "Lámpara de escritorio")))

        assertEquals(listOf("1"), find("desk lámpara"))
    }

    @Test
    fun testAKeywordMatchesWhenTheWholeQueryStartsIt() = runBlocking {
        put(document("1", keywords = listOf("LAMP-001"), text = listOf("Desk lamp")))

        assertEquals(listOf("1"), find("lamp-00"))
        assertEquals(emptyList(), find("001"))
        assertEquals(emptyList(), find("amp-001"))
    }

    @Test
    fun testABlankQueryFindsEveryDocument() = runBlocking {
        putAll(listOf(document("1"), document("2")))

        assertEquals(listOf("1", "2"), find(""))
        assertEquals(listOf("1", "2"), find("  "))
    }

    @Test
    fun testAQueryWithNoWordsOnlyMatchesKeywords() = runBlocking {
        putAll(listOf(document("1", keywords = listOf("-X")), document("2", text = listOf("anything"))))

        assertEquals(listOf("1"), find("-"))
    }

    @Test
    fun testADocumentTheQueryOnlyMatchesByItsBodyComesAfterThoseItMatchesByText() = runBlocking {
        putAll(
            listOf(
                document("1", text = listOf("Reading light"), body = listOf("A lamp for your bedside")),
                document("2", text = listOf("Desk lamp")),
                document("3", text = listOf("Chair"), body = listOf("Sits under a lamp"))
            )
        )

        assertEquals(listOf("2", "1", "3"), find("lamp"))
    }

    @Test
    fun testABodyMatchesTheStartOfAWordIgnoringCaseAndAccents() = runBlocking {
        put(document("1", body = listOf("Cuatro LÁMPARAS")))

        assertEquals(listOf("1"), find("lampara"))
        assertEquals(emptyList(), find("ampara"))
    }

    @Test
    fun testAShortWordOnlyMatchesAWholeWordOfABody() = runBlocking {
        putAll(listOf(document("1", body = listOf("Fits a tv")), document("2", body = listOf("Two lamps"))))

        assertEquals(listOf("1"), find("tv"))
        assertEquals(emptyList(), find("tw"))
        assertEquals(listOf("2"), find("lam"))
    }

    @Test
    fun testStopWordsNeverMatchABody() = runBlocking {
        put(document("1", body = listOf("The lamp you'll keep, de verdad")))

        assertEquals(emptyList(), find("the"))
        assertEquals(emptyList(), find("de ll"))
        assertEquals(listOf("1"), find("the lamp"))
    }

    @Test
    fun testABodyMatchCanTakeSomeWordsFromTheText() = runBlocking {
        put(document("1", text = listOf("Desk lamp"), body = listOf("Brass and glass")))

        assertEquals(listOf("1"), find("brass lamp"))
        assertEquals(emptyList(), find("brass chair"))
    }

    @Test
    fun testPagesRunFromTheTextMatchesOnToTheBodyMatches() = runBlocking {
        putAll((1..4).map { id -> if (id % 2 == 0) document("$id", text = listOf("lamp")) else document("$id", body = listOf("lamp")) })

        val first = index.find("lamp", BY_NAME, after = null, limit = 2)
        val second = index.find("lamp", BY_NAME, first.next, limit = 2)

        assertEquals(listOf("2", "4"), first.ids)
        assertEquals(SearchCursor(SearchIndex.TEXT_RANK, "key 4", "4"), first.next)
        assertEquals(listOf("1", "3"), second.ids)
        assertNull(second.next)
    }

    @Test
    fun testListsInTheOrderOfTheSortItsAskedForComparingBytesAndThenIds() = runBlocking {
        putAll(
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
        putAll((1..5).map { document("$it", text = listOf("lamp")) } + document("6", text = listOf("chair")))

        val first = index.find("lamp", BY_NAME, after = null, limit = 2)
        val second = index.find("lamp", BY_NAME, first.next, limit = 2)
        val last = index.find("lamp", BY_NAME, second.next, limit = 2)

        assertEquals(listOf("1", "2"), first.ids)
        assertEquals(SearchCursor(SearchIndex.TEXT_RANK, "key 2", "2"), first.next)
        assertEquals(listOf("3", "4"), second.ids)
        assertEquals(listOf("5"), last.ids)
        assertNull(last.next)
    }

    @Test
    fun testAPageThatHoldsTheLastMatchExactlyHasNoNext() = runBlocking {
        putAll(listOf(document("1"), document("2")))

        assertNull(index.find("", BY_NAME, after = null, limit = 2).next)
    }

    @Test
    fun testALaterVersionReplacesADocumentAndMovesItInTheOrder() = runBlocking {
        putAll(listOf(document("1", text = listOf("Desk lamp")), document("2")))

        put(document("1", version = 1, text = listOf("Floor lamp"), sortKeys = keys("key 3")))

        assertEquals(emptyList(), find("desk"))
        assertEquals(listOf("1"), find("floor"))
        assertEquals(listOf("2", "1"), find(""))
    }

    @Test
    fun testAnEarlierVersionIsPassedOver() = runBlocking {
        put(document("1", version = 2, text = listOf("Floor lamp")))

        put(document("1", version = 1, text = listOf("Desk lamp")))

        assertEquals(listOf("1"), find("floor"))
        assertEquals(emptyList(), find("desk"))
    }

    @Test
    fun testTheSameVersionIsWrittenAgainSoARebuildCanRewriteIt() = runBlocking {
        put(document("1", version = 1, text = listOf("Desk lamp")))

        put(document("1", version = 1, text = listOf("Floor lamp")))

        assertEquals(listOf("1"), find("floor"))
        assertEquals(emptyList(), find("desk"))
    }

    @Test
    fun testIsOnlyBuiltOnceMarkedEvenWithDocumentsInIt() = runBlocking {
        assertFalse(index.isBuilt())

        put(document("1"))
        assertFalse(index.isBuilt())

        index.markBuilt()
        assertTrue(index.isBuilt())
    }

    @Test
    fun testTheMarkIsNotADocument() = runBlocking {
        index.markBuilt()
        put(document("1"))

        assertEquals(listOf("1"), find(""))
    }

    @Test
    fun testADocumentWithoutAKeyForEachSortIsRefused() = runBlocking {
        val _ = assertFailsWith<IllegalArgumentException> {
            put(document("1", sortKeys = mapOf(BY_NAME to "a")))
        }
        assertEquals(emptyList(), find(""))
    }

    @Test
    fun testASortTheIndexDoesNotHaveIsRefused() = runBlocking {
        val _ = assertFailsWith<IllegalArgumentException> {
            index.find("", sort = "by-colour", after = null, limit = 10)
        }
    }

    @Test
    fun testFiltersMatchAnyValueOfAFacetAndEveryFacet() = runBlocking {
        putAll(
            listOf(
                document("1", facets = mapOf(COLOR to setOf("Blue"), MATERIAL to setOf("Cotton"))),
                document("2", facets = mapOf(COLOR to setOf("Red"), MATERIAL to setOf("Cotton", "Leather"))),
                document("3", facets = mapOf(COLOR to setOf("Green"), MATERIAL to setOf("Leather"))),
                document("4", facets = mapOf(MATERIAL to setOf("Cotton")))
            )
        )

        assertEquals(listOf("1", "2"), find("", filters = mapOf(COLOR to setOf("Blue", "Red"))))
        assertEquals(listOf("2"), find("", filters = mapOf(COLOR to setOf("Blue", "Red"), MATERIAL to setOf("Leather"))))
        assertEquals(emptyList(), find("", filters = mapOf(COLOR to setOf("blue"))))
    }

    @Test
    fun testAFacetWithNoValuesDoesNotNarrowTheSearch() = runBlocking {
        putAll(listOf(document("1", facets = mapOf(COLOR to setOf("Blue"))), document("2")))

        assertEquals(listOf("1", "2"), find("", filters = mapOf(COLOR to emptySet())))
    }

    @Test
    fun testFiltersAndTextNarrowTheSearchTogether() = runBlocking {
        putAll(
            listOf(
                document("1", text = listOf("Desk lamp"), facets = mapOf(COLOR to setOf("Blue"))),
                document("2", text = listOf("Desk chair"), facets = mapOf(COLOR to setOf("Blue"))),
                document("3", text = listOf("Desk lamp"), facets = mapOf(COLOR to setOf("Red")))
            )
        )

        assertEquals(listOf("1"), find("lamp", filters = mapOf(COLOR to setOf("Blue"))))
    }

    @Test
    fun testAFilteredSearchPagesFromItsCursor() = runBlocking {
        putAll((1..5).map { id -> document("$id", facets = mapOf(COLOR to setOf(if (id % 2 == 1) "Blue" else "Red"))) })
        val filters = mapOf(COLOR to setOf("Blue"))

        val first = index.find("", BY_NAME, after = null, limit = 2, filters)
        val second = index.find("", BY_NAME, after = first.next, limit = 2, filters)

        assertEquals(listOf("1", "3"), first.ids)
        assertEquals(listOf("5"), second.ids)
        assertNull(second.next)
    }

    @Test
    fun testCountsTheDocumentsWithEachValueOfEachFacet() = runBlocking {
        putAll(
            listOf(
                document("1", facets = mapOf(COLOR to setOf("Blue"), MATERIAL to setOf("Cotton"))),
                document("2", facets = mapOf(COLOR to setOf("Red"), MATERIAL to setOf("Cotton", "Leather"))),
                document("3", facets = mapOf(COLOR to setOf("Blue")))
            )
        )

        assertEquals(
            mapOf(
                COLOR to listOf(FacetCount("Blue", 2), FacetCount("Red", 1)),
                MATERIAL to listOf(FacetCount("Cotton", 2), FacetCount("Leather", 1))
            ),
            index.countFacets("", filters = emptyMap(), limit = 10)
        )
    }

    @Test
    fun testCountsOnlyTheDocumentsTheTextMatches() = runBlocking {
        putAll(
            listOf(
                document("1", text = listOf("Desk lamp"), facets = mapOf(COLOR to setOf("Blue"))),
                document("2", text = listOf("Chair"), facets = mapOf(COLOR to setOf("Red")))
            )
        )

        assertEquals(mapOf(COLOR to listOf(FacetCount("Blue", 1))), index.countFacets("lamp", filters = emptyMap(), limit = 10))
    }

    @Test
    fun testCountsTheDocumentsTheTextMatchesByTheirBody() = runBlocking {
        putAll(
            listOf(
                document("1", body = listOf("A lamp"), facets = mapOf(COLOR to setOf("Blue"))),
                document("2", body = listOf("A chair"), facets = mapOf(COLOR to setOf("Red")))
            )
        )

        assertEquals(mapOf(COLOR to listOf(FacetCount("Blue", 1))), index.countFacets("lamp", filters = emptyMap(), limit = 10))
    }

    @Test
    fun testEachFacetsCountsIgnoreItsOwnFilterButNotTheOthers() = runBlocking {
        putAll(
            listOf(
                document("1", facets = mapOf(COLOR to setOf("Blue"), MATERIAL to setOf("Cotton"))),
                document("2", facets = mapOf(COLOR to setOf("Red"), MATERIAL to setOf("Cotton"))),
                document("3", facets = mapOf(COLOR to setOf("Red"), MATERIAL to setOf("Leather")))
            )
        )

        // With Blue picked, Red still says what adding it would give, and Material counts only Blue
        assertEquals(
            mapOf(
                COLOR to listOf(FacetCount("Red", 2), FacetCount("Blue", 1)),
                MATERIAL to listOf(FacetCount("Cotton", 1))
            ),
            index.countFacets("", filters = mapOf(COLOR to setOf("Blue")), limit = 10)
        )
    }

    @Test
    fun testCountsUpToTheLimitWithTheMostDocumentsFirstThenByBytes() = runBlocking {
        putAll(
            listOf(
                document("1", facets = mapOf(COLOR to setOf("Red", "blue", "Blue"))),
                document("2", facets = mapOf(COLOR to setOf("Red")))
            )
        )

        assertEquals(
            mapOf(COLOR to listOf(FacetCount("Red", 2), FacetCount("Blue", 1))),
            index.countFacets("", filters = emptyMap(), limit = 2)
        )
    }

    @Test
    fun testCountingWithNoRoomForAValueIsRefused() = runBlocking {
        val _ = assertFailsWith<IllegalArgumentException> {
            index.countFacets("", filters = emptyMap(), limit = 0)
        }
    }

    private suspend fun find(text: String, sort: String = BY_NAME, filters: Map<String, Set<String>> = emptyMap()): List<String> =
        index.find(text, sort, after = null, limit = 10, filters).ids

    /** Writes [documents] and refreshes, since a find needn't see a write until then */
    private suspend fun putAll(documents: Collection<SearchDocument>) {
        index.putAll(documents)
        index.refresh()
    }

    private suspend fun put(document: SearchDocument) = putAll(listOf(document))

    // Keys that put documents in the order of their IDs, in both sorts, unless they're given
    private fun document(
        id: String,
        version: Long = 0,
        keywords: List<String> = emptyList(),
        text: List<String> = emptyList(),
        sortKeys: Map<String, String> = keys("key $id"),
        facets: Map<String, Set<String>> = emptyMap(),
        body: List<String> = emptyList()
    ) = SearchDocument(
        id,
        version,
        keywords,
        text,
        sortKeys,
        facets,
        body
    )

    private fun keys(key: String) = mapOf(BY_NAME to key, BY_PRICE to key)

    protected companion object {
        const val BY_NAME = "by-name"
        const val BY_PRICE = "by-price"
        const val COLOR = "color"
        const val MATERIAL = "material"
    }
}
