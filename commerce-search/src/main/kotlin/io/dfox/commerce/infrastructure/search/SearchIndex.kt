package io.dfox.commerce.infrastructure.search

/**
 * Where a read model keeps documents to be searched, such as a product's SKU and names, so that
 * finding one needn't read them all. It's built from a topic, which stays the record of truth, so
 * it can be thrown away and built again.
 *
 * Each index reads text by its own rules for each language, such as which words are its stop words
 * and how its plurals end, so two indexes needn't find quite the same documents. They don't score
 * them by relevance, though. A document ranks higher if the query matches its keywords or text
 * than if it needs its body, and documents that rank the same are in the order asked for.
 *
 * Documents are never removed, since nothing kept in one is ever deleted.
 */
interface SearchIndex {
    /** The orders that [find] can list documents in. Every document has a key for each. */
    val sorts: Set<String>

    /**
     * Keeps documents, each unless it's behind what the index has: older in any of the
     * [versions][SearchDocument.versions] the two share. So an event delivered again, or read again
     * by a rebuild, can't undo a later one, and of two writes made at once from copies a moment
     * behind, one on the product and one on its family, the one behind is refused rather than
     * kept, and can be tried again. A document that isn't behind is written again even if it's the
     * same, so a rebuild can rewrite one that hasn't changed. A [find] may not see what it wrote
     * until the index next refreshes, which on a server is a moment later, or until [refresh]
     * returns. Waiting for that on every write would let only one write a second through a
     * subscription that writes each event in turn.
     *
     * @param documents the documents
     * @return the IDs of the documents it refused as behind, which is none if it kept them all
     * @throws IllegalArgumentException if a document doesn't have a key for exactly each of [sorts]
     */
    suspend fun putAll(documents: Collection<SearchDocument>): Set<String>

    /**
     * Keeps one document, as [putAll] does.
     *
     * @param document the document
     * @return whether it kept it, which it doesn't if it's behind what the index has
     * @throws IllegalArgumentException if it doesn't have a key for exactly each of [sorts]
     */
    suspend fun put(document: SearchDocument): Boolean = putAll(listOf(document)).isEmpty()

    /** Returns once a [find] sees everything written before it was called, for a rebuild and tests */
    suspend fun refresh()

    /**
     * Finds the documents that a query matches, those of [TEXT_RANK] first, then those of
     * [BODY_RANK], each in the order asked for.
     *
     * A blank [text] matches every document, at [TEXT_RANK]. Otherwise a document matches at
     * [TEXT_RANK] if the whole of [text] starts one of its [SearchDocument.keywords], or if each of
     * the words of [text], where it has spaces, matches a word of its [SearchDocument.text], by the
     * word's start or by another form of it, such as its plural. If not, it matches at
     * [BODY_RANK] if each word of [text] matches a word of its text or of its
     * [SearchDocument.body], or is a stop word, and one word matches its body. A word of a body
     * is only matched by its start if what was typed has at least [MIN_BODY_PREFIX] letters. All of
     * it ignores case and accents. A word with no letter or digit, such as `-`, matches nothing
     * but a keyword. A document matches [filters] if, for each facet, it has one of the facet's
     * values, and a facet given no values doesn't narrow anything.
     *
     * If it's [grouped], it gives one of each group's documents that match, at the best rank any of
     * them has, and a group that one page gave is never given again by a later one. Which of them
     * it gives isn't said.
     *
     * @param text what was typed
     * @param sort the order, one of [sorts]
     * @param after where the last page ended, or null to start from the first
     * @param limit the most documents on the page
     * @param filters the values a document must have one of, for each facet
     * @param grouped whether to give one document of each group
     * @return the page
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
     * Counts how many groups of the documents a query matches, at either rank, as [find] matches
     * them, have each value of each facet. A group has a value if one document that matches does,
     * and counts once. Each facet's counts are narrowed by every one of [filters] but its own, so a
     * value of a facet that's filtered on says how many groups adding it would give.
     *
     * @param text what was typed
     * @param filters the values a document must have one of, for each facet
     * @param limit the most values to count for each facet
     * @return each facet's values, those with the most groups first, then by their UTF-8 bytes,
     * leaving out a value no document has
     * @throws IllegalArgumentException if [limit] is less than 1
     */
    suspend fun countFacets(text: String, filters: Map<String, Set<String>>, limit: Int): Map<String, List<FacetCount>>

    /**
     * Says whether the index has been built from everything, so whoever keeps it knows whether to
     * build it. A new index isn't, even after documents are put in it, since a subscription may put
     * one before the index has been built from everything.
     *
     * @return true if [markBuilt] has been called on this index
     */
    suspend fun isBuilt(): Boolean

    /** Records that the index has been built from everything, which it keeps until it's thrown away */
    suspend fun markBuilt()

    /** The ranks a document can match at, and the shortest start of a word of a body that matches */
    companion object {
        /** The rank of a document that a query matches by its keywords or text */
        const val TEXT_RANK = 2

        /** The rank of a document that a query only matches with the help of its body */
        const val BODY_RANK = 1

        /**
         * The fewest letters that match the start of a word of a body, such as `pan` in `pans`. A
         * shorter word, such as `tv`, must be the whole word, or almost every body would match.
         */
        const val MIN_BODY_PREFIX = 3
    }
}
