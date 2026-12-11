package io.dfox.commerce.infrastructure.search

import java.util.Locale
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
    fun `finds a document by the start of a word ignoring case and accents`() = runBlocking {
        put(document("1", text = spanish("Lámpara de mesa")))

        assertEquals(listOf("1"), find("LAMP"))
        assertEquals(listOf("1"), find("mesa"))
        assertEquals(emptyList(), find("ampara"))
    }

    @Test
    fun `each word of the query must start a word of the text`() = runBlocking {
        put(document("1", text = english("Desk lamp")))

        assertEquals(listOf("1"), find("la de"))
        assertEquals(emptyList(), find("desk chair"))
    }

    @Test
    fun `the words can come from any of a documents texts in any language`() = runBlocking {
        put(document("1", text = english("Desk lamp") + spanish("Lámpara de escritorio")))

        assertEquals(listOf("1"), find("desk lámpara"))
    }

    @Test
    fun `a keyword matches when the whole query starts it`() = runBlocking {
        put(document("1", keywords = listOf("LAMP-001"), text = english("Desk lamp")))

        assertEquals(listOf("1"), find("lamp-00"))
        assertEquals(emptyList(), find("001"))
        assertEquals(emptyList(), find("amp-001"))
    }

    @Test
    fun `a blank query finds every document`() = runBlocking {
        putAll(listOf(document("1"), document("2")))

        assertEquals(listOf("1", "2"), find(""))
        assertEquals(listOf("1", "2"), find("  "))
    }

    @Test
    fun `a query with no words only matches keywords`() = runBlocking {
        putAll(listOf(document("1", keywords = listOf("-X")), document("2", text = english("anything"))))

        assertEquals(listOf("1"), find("-"))
    }

    @Test
    fun `a document the query only matches by its body comes after those it matches by text`() = runBlocking {
        putAll(
            listOf(
                document("1", text = english("Reading light"), body = english("A lamp for your bedside")),
                document("2", text = english("Desk lamp")),
                document("3", text = english("Chair"), body = english("Sits under a lamp"))
            )
        )

        assertEquals(listOf("2", "1", "3"), find("lamp"))
    }

    @Test
    fun `a body matches the start of a word ignoring case and accents`() = runBlocking {
        put(document("1", body = spanish("Cuatro LÁMPARAS")))

        assertEquals(listOf("1"), find("lampara"))
        assertEquals(emptyList(), find("ampara"))
    }

    @Test
    fun `a short word only matches a whole word of a body`() = runBlocking {
        putAll(listOf(document("1", body = english("Fits a tv")), document("2", body = english("Two lamps"))))

        assertEquals(listOf("1"), find("tv"))
        assertEquals(emptyList(), find("tw"))
        assertEquals(listOf("2"), find("lam"))
    }

    @Test
    fun `a language's stop words never match its body`() = runBlocking {
        putAll(listOf(document("1", body = english("The lamp for you")), document("2", body = spanish("La lámpara de verdad"))))

        assertEquals(emptyList(), find("the"))
        assertEquals(emptyList(), find("de la"))
        assertEquals(listOf("1", "2"), find("the lamp"))
    }

    @Test
    fun `a word matches another form of it by its language's stems`() = runBlocking {
        putAll(
            listOf(
                document("1", text = english("Desk lamp")),
                document("2", text = spanish("Lámpara")),
                document("3", body = english("Holds a book"))
            )
        )

        assertEquals(listOf("1"), find("lamps"))
        assertEquals(listOf("2"), find("lámparas"))
        assertEquals(listOf("3"), find("books"))
    }

    @Test
    fun `a body match can take some words from the text`() = runBlocking {
        put(document("1", text = english("Desk lamp"), body = english("Brass and glass")))

        assertEquals(listOf("1"), find("brass lamp"))
        assertEquals(emptyList(), find("brass chair"))
    }

    @Test
    fun `pages run from the text matches on to the body matches`() = runBlocking {
        putAll((1..4).map { id -> if (id % 2 == 0) document("$id", text = english("lamp")) else document("$id", body = english("lamp")) })

        val first = index.find("lamp", BY_NAME, after = null, limit = 2)
        val second = index.find("lamp", BY_NAME, first.next, limit = 2)

        assertEquals(listOf("2", "4"), first.ids)
        assertEquals(SearchCursor(SearchIndex.TEXT_RANK, "key 4", "4"), first.next)
        assertEquals(listOf("1", "3"), second.ids)
        assertNull(second.next)
    }

    @Test
    fun `lists in the order of the sort it's asked for comparing bytes and then IDs`() = runBlocking {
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
    fun `reads a page at a time from after the last one's place`() = runBlocking {
        putAll((1..5).map { document("$it", text = english("lamp")) } + document("6", text = english("chair")))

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
    fun `a page that holds nothing is refused`() = runBlocking {
        val _ = assertFailsWith<IllegalArgumentException> {
            index.find("", BY_NAME, after = null, limit = 0)
        }
    }

    @Test
    fun `a place among the body matches of a query with no words finds nothing`() = runBlocking {
        putAll(listOf(document("1"), document("2")))

        val place = SearchCursor(SearchIndex.BODY_RANK, "key 1", "1")

        listOf(false, true).forEach { grouped ->
            val page = index.find("", BY_NAME, place, limit = 10, grouped = grouped)
            assertEquals(emptyList(), page.ids)
            assertNull(page.next)
        }
    }

    @Test
    fun `a page that holds the last match exactly has no next`() = runBlocking {
        putAll(listOf(document("1"), document("2")))

        assertNull(index.find("", BY_NAME, after = null, limit = 2).next)
    }

    @Test
    fun `a later version replaces a document and moves it in the order`() = runBlocking {
        putAll(listOf(document("1", text = english("Desk lamp")), document("2")))

        put(document("1", versions = versions(product = 1), text = english("Floor lamp"), sortKeys = keys("key 3")))

        assertEquals(emptyList(), find("desk"))
        assertEquals(listOf("1"), find("floor"))
        assertEquals(listOf("2", "1"), find(""))
    }

    @Test
    fun `an earlier version is passed over, and said to be refused`() = runBlocking {
        put(document("1", versions = versions(product = 2), text = english("Floor lamp")))

        assertEquals(setOf("1"), write(document("1", versions = versions(product = 1), text = english("Desk lamp"))))

        assertEquals(listOf("1"), find("floor"))
        assertEquals(emptyList(), find("desk"))
    }

    @Test
    fun `the same version is written again so a rebuild can rewrite it`() = runBlocking {
        put(document("1", versions = versions(product = 1), text = english("Desk lamp")))

        assertEquals(emptySet(), write(document("1", versions = versions(product = 1), text = english("Floor lamp"))))

        assertEquals(listOf("1"), find("floor"))
        assertEquals(emptyList(), find("desk"))
    }

    @Test
    fun `a document behind on one version is refused, even ahead on another, whichever is written first`() = runBlocking {
        // A product and its family changed at once, and each write had a copy of the other a moment behind
        val productChanged = document("1", versions = versions(product = 2, family = 1), text = english("Floor lamp"))
        val familyChanged = document("1", versions = versions(product = 1, family = 2), text = english("Desk lamp"))
        put(document("1", versions = versions(product = 1, family = 1)))

        assertEquals(emptySet(), write(productChanged))
        assertEquals(setOf("1"), write(familyChanged))
        assertEquals(listOf("1"), find("floor"))

        // The family's write, tried again once its copy of the product has caught up, has both changes
        assertEquals(emptySet(), write(document("1", versions = versions(product = 2, family = 2), text = english("Floor lamp"))))
    }

    @Test
    fun `a document is only compared on the versions it shares with the one kept`() = runBlocking {
        // A product that left one family for another, whose version is lower
        put(document("1", versions = mapOf("product" to 1L, "family:a" to 5L), text = english("Desk lamp")))

        assertEquals(emptySet(), write(document("1", versions = mapOf("product" to 2L, "family:b" to 1L), text = english("Floor lamp"))))

        assertEquals(listOf("1"), find("floor"))
    }

    @Test
    fun `is only built once marked even with documents in it`() = runBlocking {
        assertFalse(index.isBuilt())

        put(document("1"))
        assertFalse(index.isBuilt())

        index.markBuilt()
        assertTrue(index.isBuilt())
    }

    @Test
    fun `the mark is not a document`() = runBlocking {
        index.markBuilt()
        put(document("1"))

        assertEquals(listOf("1"), find(""))
    }

    @Test
    fun `a document without a key for each sort is refused`() = runBlocking {
        val _ = assertFailsWith<IllegalArgumentException> {
            put(document("1", sortKeys = mapOf(BY_NAME to "a")))
        }
        assertEquals(emptyList(), find(""))
    }

    @Test
    fun `a sort the index does not have is refused`() = runBlocking {
        val _ = assertFailsWith<IllegalArgumentException> {
            index.find("", sort = "by-colour", after = null, limit = 10)
        }
    }

    @Test
    fun `filters match any value of a facet and every facet`() = runBlocking {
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
    fun `a facet with no values does not narrow the search`() = runBlocking {
        putAll(listOf(document("1", facets = mapOf(COLOR to setOf("Blue"))), document("2")))

        assertEquals(listOf("1", "2"), find("", filters = mapOf(COLOR to emptySet())))
    }

    @Test
    fun `filters and text narrow the search together`() = runBlocking {
        putAll(
            listOf(
                document("1", text = english("Desk lamp"), facets = mapOf(COLOR to setOf("Blue"))),
                document("2", text = english("Desk chair"), facets = mapOf(COLOR to setOf("Blue"))),
                document("3", text = english("Desk lamp"), facets = mapOf(COLOR to setOf("Red")))
            )
        )

        assertEquals(listOf("1"), find("lamp", filters = mapOf(COLOR to setOf("Blue"))))
    }

    @Test
    fun `a filtered search pages from its cursor`() = runBlocking {
        putAll((1..5).map { id -> document("$id", facets = mapOf(COLOR to setOf(if (id % 2 == 1) "Blue" else "Red"))) })
        val filters = mapOf(COLOR to setOf("Blue"))

        val first = index.find("", BY_NAME, after = null, limit = 2, filters)
        val second = index.find("", BY_NAME, after = first.next, limit = 2, filters)

        assertEquals(listOf("1", "3"), first.ids)
        assertEquals(listOf("5"), second.ids)
        assertNull(second.next)
    }

    @Test
    fun `counts the documents with each value of each facet`() = runBlocking {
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
    fun `counts only the documents the text matches`() = runBlocking {
        putAll(
            listOf(
                document("1", text = english("Desk lamp"), facets = mapOf(COLOR to setOf("Blue"))),
                document("2", text = english("Chair"), facets = mapOf(COLOR to setOf("Red")))
            )
        )

        assertEquals(mapOf(COLOR to listOf(FacetCount("Blue", 1))), index.countFacets("lamp", filters = emptyMap(), limit = 10))
    }

    @Test
    fun `counts the documents the text matches by their body`() = runBlocking {
        putAll(
            listOf(
                document("1", body = english("A lamp"), facets = mapOf(COLOR to setOf("Blue"))),
                document("2", body = english("A chair"), facets = mapOf(COLOR to setOf("Red")))
            )
        )

        assertEquals(mapOf(COLOR to listOf(FacetCount("Blue", 1))), index.countFacets("lamp", filters = emptyMap(), limit = 10))
    }

    @Test
    fun `each facet's counts ignore its own filter but not the others`() = runBlocking {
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
    fun `counts up to the limit with the most documents first then by bytes`() = runBlocking {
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
    fun `counting with no room for a value is refused`() = runBlocking {
        val _ = assertFailsWith<IllegalArgumentException> {
            index.countFacets("", filters = emptyMap(), limit = 0)
        }
    }

    @Test
    fun `a grouped search gives one document of each group`() = runBlocking {
        putAll(listOf(member("1", "lead"), member("2", "lead"), document("3"), member("4", "hoodie")))

        val found = index.find("", BY_NAME, after = null, limit = 10, grouped = true).ids

        // The hoodie's key comes before the rest, which start "key"
        assertEquals(3, found.size)
        assertEquals("4", found.first())
        assertEquals(1, found.count { it in setOf("1", "2") })
        assertTrue("3" in found)
        assertEquals(4, find("").size)
    }

    @Test
    fun `a group is found by the document that matches`() = runBlocking {
        putAll(
            listOf(
                member("1", "lead", text = english("Lead, black"), facets = mapOf(COLOR to setOf("Black"))),
                member("2", "lead", text = english("Lead, red"), facets = mapOf(COLOR to setOf("Red")))
            )
        )

        assertEquals(listOf("2"), index.find("red", BY_NAME, after = null, limit = 10, grouped = true).ids)
        assertEquals(
            listOf("1"),
            index.find("lead", BY_NAME, after = null, limit = 10, mapOf(COLOR to setOf("Black")), grouped = true).ids
        )
    }

    @Test
    fun `a group must have one document that matches every filter`() = runBlocking {
        putAll(
            listOf(
                member("1", "hoodie", facets = mapOf(COLOR to setOf("Black"), MATERIAL to setOf("Cotton"))),
                member("2", "hoodie", facets = mapOf(COLOR to setOf("Red"), MATERIAL to setOf("Leather")))
            )
        )
        val filters = mapOf(COLOR to setOf("Black"), MATERIAL to setOf("Leather"))

        assertEquals(emptyList(), index.find("", BY_NAME, after = null, limit = 10, filters, grouped = true).ids)
    }

    @Test
    fun `grouped pages give each group once and count groups in them`() = runBlocking {
        putAll((1..5).flatMap { group -> (1..3).map { member("$group-$it", "group $group") } })

        val pages = groupedPages("", size = 2)

        assertEquals(listOf(2, 2, 1), pages.map { it.size })
        assertEquals((1..5).map { "$it" }, pages.flatten().map { it.substringBefore("-") })
    }

    @Test
    fun `a group matched by its text is not given again by its body`() = runBlocking {
        putAll(
            (1..4).flatMap { group ->
                listOf(
                    member("$group-text", "group $group", text = english("lamp")),
                    member("$group-body", "group $group", body = english("A lamp"))
                )
            } + (5..7).map { group -> member("$group-body", "group $group", body = english("A lamp")) }
        )

        val pages = groupedPages("lamp", size = 2)

        assertEquals(
            listOf(listOf("1-text", "2-text"), listOf("3-text", "4-text"), listOf("5-body", "6-body"), listOf("7-body")),
            pages
        )
    }

    @Test
    fun `groups with the same key are paged by their IDs`() = runBlocking {
        putAll((1..4).map { document("$it", sortKeys = keys("same")) })

        assertEquals(listOf(listOf("1", "2", "3"), listOf("4")), groupedPages("", size = 3))
    }

    @Test
    fun `a group counts once for each value one of its documents has`() = runBlocking {
        putAll(
            listOf(
                member("1", "hoodie", facets = mapOf(COLOR to setOf("Black"), MATERIAL to setOf("Cotton"))),
                member("2", "hoodie", facets = mapOf(COLOR to setOf("Red"), MATERIAL to setOf("Cotton"))),
                document("3", facets = mapOf(COLOR to setOf("Red")))
            )
        )

        assertEquals(
            mapOf(
                COLOR to listOf(FacetCount("Red", 2), FacetCount("Black", 1)),
                MATERIAL to listOf(FacetCount("Cotton", 1))
            ),
            index.countFacets("", filters = emptyMap(), limit = 10)
        )
    }

    /** Every page of a grouped search for [text], [size] groups at a time */
    private suspend fun groupedPages(text: String, size: Int): List<List<String>> {
        val pages = mutableListOf<List<String>>()
        var after: SearchCursor? = null
        do {
            val page = index.find(text, BY_NAME, after, size, grouped = true)
            pages += page.ids
            after = page.next
        } while (after != null)
        return pages
    }

    // One of a group's documents, all of which have the same keys
    private fun member(
        id: String,
        group: String,
        text: Map<Locale, List<String>> = emptyMap(),
        body: Map<Locale, List<String>> = emptyMap(),
        facets: Map<String, Set<String>> = emptyMap()
    ) = document(
        id,
        text = text,
        sortKeys = keys(group),
        facets = facets,
        body = body
    ).copy(group = group)

    private suspend fun find(text: String, sort: String = BY_NAME, filters: Map<String, Set<String>> = emptyMap()): List<String> =
        index.find(text, sort, after = null, limit = 10, filters).ids

    /** Writes [documents] and refreshes, since a find needn't see a write until then */
    private suspend fun putAll(documents: Collection<SearchDocument>) {
        val _ = write(*documents.toTypedArray())
    }

    private suspend fun put(document: SearchDocument) = putAll(listOf(document))

    /** Writes [documents] and refreshes, so a find sees them, and gives the IDs refused */
    private suspend fun write(vararg documents: SearchDocument): Set<String> {
        val refused = index.putAll(documents.toList())
        index.refresh()
        return refused
    }

    /** A product's version, and its family's if it has one */
    private fun versions(product: Long, family: Long? = null): Map<String, Long> =
        mapOf("product" to product) + listOfNotNull(family?.let { "family:a" to it })

    // Keys that put documents in the order of their IDs, in both sorts, unless they're given
    private fun document(
        id: String,
        versions: Map<String, Long> = versions(product = 0),
        keywords: List<String> = emptyList(),
        text: Map<Locale, List<String>> = emptyMap(),
        sortKeys: Map<String, String> = keys("key $id"),
        facets: Map<String, Set<String>> = emptyMap(),
        body: Map<Locale, List<String>> = emptyMap()
    ) = SearchDocument(
        id,
        versions,
        keywords,
        text,
        sortKeys,
        facets,
        body
    )

    private fun keys(key: String) = mapOf(BY_NAME to key, BY_PRICE to key)

    private fun english(vararg texts: String) = mapOf(Locale.ENGLISH to texts.toList())

    private fun spanish(vararg texts: String) = mapOf(Locale.forLanguageTag("es") to texts.toList())

    protected companion object {
        const val BY_NAME = "by-name"
        const val BY_PRICE = "by-price"
        const val COLOR = "color"
        const val MATERIAL = "material"
    }
}
