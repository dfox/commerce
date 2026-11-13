package io.dfox.commerce.infrastructure.search

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.TreeSet

/**
 * An index in memory, for tests and for running without a server. Each order is kept sorted, so a
 * search reads from its place onwards, and checks each document against the query until it has a
 * page. It reads the order once for each rank, the higher first, keeping the documents of that
 * rank. Changes and reads take one lock, so a search never sees part of a write.
 */
class InMemorySearchIndex(override val sorts: Set<String>) : SearchIndex {

    /** A document with its keywords and words already normalized, as they're compared */
    private class Indexed(
        val document: SearchDocument,
        val keywords: List<String>,
        val words: Set<String>,
        val bodyWords: Set<String>
    )

    /** A document's place in one of the orders, whatever it's ranked */
    private data class Place(val sortKey: String, val id: String)

    private val lock = Mutex()

    private val documents = mutableMapOf<String, Indexed>()

    // Ordered by UTF-8 bytes, as a server compares keyword values
    private val orders: Map<String, TreeSet<Place>> = sorts.associateWith { TreeSet(BY_PLACE) }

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
        val query = Query(text)
        return lock.withLock {
            val found = RANKS.asSequence()
                .filter { rank -> after == null || rank <= after.rank }
                .flatMap { rank ->
                    val from = if (after != null && rank == after.rank) order.tailSet(Place(after.sortKey, after.id), false) else order
                    from.asSequence()
                        .filter { place -> documents.getValue(place.id).let { rankOf(it, query) == rank && matches(it.document, filters) } }
                        .map { place -> SearchCursor(rank, place.sortKey, place.id) }
                }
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
        val query = Query(text)
        return lock.withLock {
            val counts = mutableMapOf<String, MutableMap<String, Int>>()
            documents.values.filter { rankOf(it, query) != null }.forEach { indexed ->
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

    /** A write is seen as soon as it returns, so there's nothing to wait for */
    override suspend fun refresh() = Unit

    /** Replaces the document with [document], unless the one kept is a later version */
    private fun putLocked(document: SearchDocument) {
        val kept = documents[document.id]
        if (kept != null) {
            if (kept.document.version > document.version) {
                return
            }
            kept.document.sortKeys.forEach { (sort, key) ->
                val _ = orders.getValue(sort).remove(Place(key, document.id))
            }
        }
        documents[document.id] = Indexed(
            document,
            keywords = document.keywords.map(SearchText::normalize),
            words = document.text.flatMap(SearchText::words).toSet(),
            bodyWords = document.body.flatMap(SearchText::bodyWords).toSet()
        )
        document.sortKeys.forEach { (sort, key) ->
            val _ = orders.getValue(sort).add(Place(key, document.id))
        }
    }

    private fun checkSortKeys(document: SearchDocument) {
        if (document.sortKeys.keys != sorts) {
            throw IllegalArgumentException("${document.id} has sort keys for ${document.sortKeys.keys}, not $sorts")
        }
    }

    /** What was typed, read the ways it's matched */
    private class Query(text: String) {
        val whole = SearchText.normalize(text)
        val words = SearchText.words(text)
        val bodyWords = SearchText.bodyWords(text)
    }

    /** How well [query] matches [indexed], as [SearchIndex.find] says, or null if it doesn't */
    private fun rankOf(indexed: Indexed, query: Query): Int? =
        if (query.whole.isEmpty() ||
            indexed.keywords.any { it.startsWith(query.whole) } ||
            (query.words.isNotEmpty() && query.words.all { word -> startsAWord(indexed, word) })
        ) {
            SearchIndex.TEXT_RANK
        }
        else if (query.bodyWords.isNotEmpty() &&
            query.bodyWords.all { word -> startsAWord(indexed, word) || indexed.bodyWords.any { SearchText.matchesBodyWord(word, it) } }
        ) {
            SearchIndex.BODY_RANK
        }
        else {
            null
        }

    private fun startsAWord(indexed: Indexed, word: String) = indexed.words.any { it.startsWith(word) }

    /** Whether [document] has one of the values of each facet in [filters] that has any */
    private fun matches(document: SearchDocument, filters: Map<String, Set<String>>): Boolean =
        filters.all { (facet, values) -> values.isEmpty() || document.facets[facet].orEmpty().any { it in values } }

    private companion object {
        val BY_UTF8 = Comparator<String> { a, b -> java.util.Arrays.compareUnsigned(a.toByteArray(), b.toByteArray()) }
        val BY_PLACE: Comparator<Place> = compareBy(BY_UTF8, Place::sortKey).thenBy(BY_UTF8, Place::id)

        // The higher first
        val RANKS = listOf(SearchIndex.TEXT_RANK, SearchIndex.BODY_RANK)
    }
}
