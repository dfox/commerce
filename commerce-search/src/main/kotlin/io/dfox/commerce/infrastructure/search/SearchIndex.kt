package io.dfox.commerce.infrastructure.search

/**
 * Where a read model keeps documents to be searched, such as a product's SKU and names, so that
 * finding one needn't read them all. It's built from a topic, which stays the record of truth, so
 * it can be thrown away and built again.
 *
 * Text is matched by [SearchText] here rather than by the server's own analysis, so that every
 * index finds the same documents for the same query. That gives up stemming and relevance, which
 * a list ordered by name doesn't use.
 *
 * Documents are never removed, since nothing kept in one is ever deleted.
 */
interface SearchIndex {
    /** The orders that [find] can list documents in. Every document has a key for each. */
    val sorts: Set<String>

    /**
     * Keeps each of [documents], unless the index has a later version of it, so that an event
     * delivered again, or read again by a rebuild, can't undo a later one. The same version is
     * written again, so a rebuild can rewrite a document whose version hasn't changed. A [find]
     * that starts once this returns sees what it wrote.
     *
     * @throws IllegalArgumentException if a document doesn't have a key for exactly each of [sorts]
     */
    suspend fun putAll(documents: Collection<SearchDocument>)

    suspend fun put(document: SearchDocument) = putAll(listOf(document))

    /**
     * Up to [limit] documents that [text] and [filters] match, in the order of [sort], after
     * [after], or from the first if it's null. A blank [text] matches every document. Otherwise a
     * document matches if the whole of [text] starts one of its [SearchDocument.keywords], or if
     * each of the words of [text] starts a word of its [SearchDocument.text]. Both ignore case and
     * accents. A document matches [filters] if, for each facet, it has one of the facet's values,
     * and a facet given no values doesn't narrow anything.
     *
     * @throws IllegalArgumentException if [sort] isn't one of [sorts], or [limit] is less than 1
     */
    suspend fun find(
        text: String,
        sort: String,
        after: SearchCursor?,
        limit: Int,
        filters: Map<String, Set<String>> = emptyMap()
    ): SearchPage

    /**
     * How many of the documents that [text] matches have each value of each facet, as [find]
     * matches them. Each facet's counts are narrowed by every one of [filters] but its own, so a
     * value of a facet that's filtered on says how many documents adding it would give. Each facet
     * has up to [limit] values, those with the most documents first, then by their UTF-8 bytes,
     * and a value no document has isn't counted.
     *
     * @throws IllegalArgumentException if [limit] is less than 1
     */
    suspend fun countFacets(text: String, filters: Map<String, Set<String>>, limit: Int): Map<String, List<FacetCount>>

    /** Whether the index has no documents, as when it's new, so whoever keeps it knows to build it */
    suspend fun isEmpty(): Boolean
}
