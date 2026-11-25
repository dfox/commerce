package io.dfox.commerce.infrastructure.search

/**
 * Where a read model keeps documents to be searched, such as a product's SKU and names, so that
 * finding one needn't read them all. It's built from a topic, which stays the record of truth, so
 * it can be thrown away and built again.
 *
 * Text is matched by [SearchText] here rather than by the server's own analysis, so that every
 * index finds the same documents for the same query, in the same order. That gives up stemming and
 * scoring by relevance. Instead, a document ranks higher if the query matches its keywords or
 * text than if it needs its body, and documents that rank the same are in the order asked for.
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
     * or [isEmpty] may not see what it wrote until the index next refreshes, which on a server is
     * a moment later, or until [refresh] returns. Waiting for that on every write would let only
     * one write a second through a subscription that writes each event in turn.
     *
     * @throws IllegalArgumentException if a document doesn't have a key for exactly each of [sorts]
     */
    suspend fun putAll(documents: Collection<SearchDocument>)

    suspend fun put(document: SearchDocument) = putAll(listOf(document))

    /** Returns once a [find] sees everything written before it was called, for a rebuild and tests */
    suspend fun refresh()

    suspend fun findAll(limit: Int): SearchPage

    /**
     * Up to [limit] documents that [text] and [filters] match, those of [TEXT_RANK] first, then
     * those of [BODY_RANK], each in the order of [sort], after [after], or from the first if it's
     * null. A blank [text] matches every document, at [TEXT_RANK]. Otherwise a document matches at
     * [TEXT_RANK] if the whole of [text] starts one of its [SearchDocument.keywords], or if each of
     * the words of [text] starts a word of its [SearchDocument.text]. If not, it matches at
     * [BODY_RANK] if [text] has words other than stop words, and each of those starts a word of its
     * text or matches a word of its [SearchDocument.body], as [SearchText.matchesBodyWord] says.
     * All of it ignores case and accents. A document matches [filters] if, for each facet, it has
     * one of the facet's values, and a facet given no values doesn't narrow anything.
     *
     * If it's [grouped], it gives one of each group's documents that match, at the best rank any of
     * them has, and a group that one page gave is never given again by a later one. Which of them
     * it gives isn't said.
     *
     * @throws IllegalArgumentException if [sort] isn't one of [sorts], or [limit] is less than 1
     */
    suspend fun find(
        text: String,
        sort: String,
        after: SearchCursor?,
        limit: Int,
        filters: Map<String, Set<String>> = emptyMap(),
        grouped: Boolean = false
    ): SearchPage

    /**
     * How many groups of the documents that [text] matches, at either rank, have each value of each facet, as [find]
     * matches them. A group has a value if one document that matches does, and counts once. Each facet's counts are narrowed by every one of [filters] but its own, so a
     * value of a facet that's filtered on says how many groups adding it would give. Each facet
     * has up to [limit] values, those with the most groups first, then by their UTF-8 bytes,
     * and a value no document has isn't counted.
     *
     * @throws IllegalArgumentException if [limit] is less than 1
     */
    suspend fun countFacets(text: String, filters: Map<String, Set<String>>, limit: Int): Map<String, List<FacetCount>>

    /**
     * Whether [markBuilt] has been called on this index, so whoever keeps it knows whether to
     * build it. A new index isn't, even after documents are put in it, since a subscription may
     * put one before the index has been built from everything.
     */
    suspend fun isBuilt(): Boolean

    /** Records that the index has been built from everything, which it keeps until it's thrown away */
    suspend fun markBuilt()

    companion object {
        /** The rank of a document that a query matches by its keywords or text */
        const val TEXT_RANK = 2

        /** The rank of a document that a query only matches with the help of its body */
        const val BODY_RANK = 1
    }
}
