package io.dfox.commerce.infrastructure.search

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.TreeSet

/**
 * An index in memory, for tests and for running without a server. Each order is kept sorted, so a
 * search reads from its place onwards, and checks each document against the query until it has a
 * page. Changes and reads take one lock, so a search never sees part of a write.
 */
class InMemorySearchIndex(override val sorts: Set<String>) : SearchIndex {

    /** A document with its keywords and words already normalized, as they're compared */
    private class Indexed(val document: SearchDocument, val keywords: List<String>, val words: Set<String>)

    private val lock = Mutex()

    private val documents = mutableMapOf<String, Indexed>()

    // Ordered by UTF-8 bytes, as a server compares keyword values
    private val orders: Map<String, TreeSet<SearchCursor>> = sorts.associateWith { TreeSet(BY_PLACE) }

    override suspend fun putAll(documents: Collection<SearchDocument>) {
        documents.forEach { document -> checkSortKeys(document) }
        lock.withLock {
            documents.forEach { document -> putLocked(document) }
        }
    }

    override suspend fun find(
        text: String,
        sort: String,
        after: SearchCursor?,
        limit: Int,
        filters: Map<String, Set<String>>
    ): SearchPage {
        val order = orders[sort] ?: throw IllegalArgumentException("Not one of the index's sorts: $sort")
        if (limit < 1) {
            throw IllegalArgumentException("A page must hold at least one document, not $limit")
        }
        val query = SearchText.normalize(text)
        val words = SearchText.words(text)
        return lock.withLock {
            val from = if (after == null) order else order.tailSet(after, false)
            val found = from.asSequence()
                .filter { place -> documents.getValue(place.id).let { matches(it, query, words) && matches(it.document, filters) } }
                .take(limit + 1)
                .toList()
            if (found.size > limit) {
                SearchPage(found.take(limit).map { it.id }, found[limit - 1])
            }
            else {
                SearchPage(found.map { it.id }, null)
            }
        }
    }

    // Counts every document the text matches, since each facet is narrowed by a different set of filters
    override suspend fun countFacets(text: String, filters: Map<String, Set<String>>, limit: Int): Map<String, List<FacetCount>> {
        if (limit < 1) {
            throw IllegalArgumentException("A facet must have room for at least one value, not $limit")
        }
        val query = SearchText.normalize(text)
        val words = SearchText.words(text)
        return lock.withLock {
            val counts = mutableMapOf<String, MutableMap<String, Int>>()
            documents.values.filter { matches(it, query, words) }.forEach { indexed ->
                indexed.document.facets.forEach { (facet, values) ->
                    if (matches(indexed.document, filters - facet)) {
                        val facetCounts = counts.getOrPut(facet) { mutableMapOf() }
                        values.forEach { value -> facetCounts[value] = (facetCounts[value] ?: 0) + 1 }
                    }
                }
            }
            counts.mapValues { (_, facetCounts) ->
                facetCounts.map { (value, count) -> FacetCount(value, count) }
                    .sortedWith(compareByDescending<FacetCount> { it.count }.thenBy(BY_UTF8) { it.value })
                    .take(limit)
            }
        }
    }

    override suspend fun isEmpty(): Boolean = lock.withLock { documents.isEmpty() }

    /** Replaces the document with [document], unless the one kept is a later version */
    private fun putLocked(document: SearchDocument) {
        val kept = documents[document.id]
        if (kept != null) {
            if (kept.document.version > document.version) {
                return
            }
            kept.document.sortKeys.forEach { (sort, key) ->
                val _ = orders.getValue(sort).remove(SearchCursor(key, document.id))
            }
        }
        documents[document.id] = Indexed(
            document,
            keywords = document.keywords.map(SearchText::normalize),
            words = document.text.flatMap(SearchText::words).toSet()
        )
        document.sortKeys.forEach { (sort, key) ->
            val _ = orders.getValue(sort).add(SearchCursor(key, document.id))
        }
    }

    private fun checkSortKeys(document: SearchDocument) {
        if (document.sortKeys.keys != sorts) {
            throw IllegalArgumentException("${document.id} has sort keys for ${document.sortKeys.keys}, not $sorts")
        }
    }

    /** Whether [indexed] has a keyword that [query] starts, or a word that each of [words] starts */
    private fun matches(indexed: Indexed, query: String, words: Set<String>): Boolean =
        query.isEmpty() ||
            indexed.keywords.any { it.startsWith(query) } ||
            (words.isNotEmpty() && words.all { word -> indexed.words.any { it.startsWith(word) } })

    /** Whether [document] has one of the values of each facet in [filters] that has any */
    private fun matches(document: SearchDocument, filters: Map<String, Set<String>>): Boolean =
        filters.all { (facet, values) -> values.isEmpty() || document.facets[facet].orEmpty().any { it in values } }

    private companion object {
        val BY_UTF8 = Comparator<String> { a, b -> java.util.Arrays.compareUnsigned(a.toByteArray(), b.toByteArray()) }
        val BY_PLACE: Comparator<SearchCursor> = compareBy(BY_UTF8, SearchCursor::sortKey).thenBy(BY_UTF8, SearchCursor::id)
    }
}
