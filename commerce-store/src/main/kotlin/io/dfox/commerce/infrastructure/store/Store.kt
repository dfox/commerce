package io.dfox.commerce.infrastructure.store

/** A kind of value that a store keeps by key, such as each product by its ID, under [name] */
data class ValueSpec<V : Any>(val name: String)

/**
 * Where repositories keep their copy of what their topics hold, so that it needn't fit in the
 * application's memory, and survives a restart. The topics are the record of truth: each change
 * is written with the position in its topic that it reflects, so a repository can catch up from
 * there rather than reading the topic from the start.
 *
 * Values are kept by key, and found again one at a time or several at once. An index keeps
 * members in order, compared by their UTF-8 bytes, so a member is a key that sorts as its
 * repository needs, such as a SKU, or a time written so that it sorts.
 *
 * Several nodes can share a store, each writing its copy of the streams it owns. A node that
 * takes a log's stream over [claim]s it, and fences each write with the epoch it was given, so that
 * a node that lost the stream without knowing, such as one that was paused, can't write over the
 * new owner's copy.
 */
interface Store {
    suspend fun <V : Any> find(spec: ValueSpec<V>, key: String): V?

    /** The values that [keys] have. A key with none is left out. */
    suspend fun <V : Any> findAll(spec: ValueSpec<V>, keys: Collection<String>): Map<String, V>

    /** Up to [limit] of [index]'s members, in order, after [after], or from the first if it's null */
    suspend fun findMembers(index: String, after: String?, limit: Int): List<String>

    /** The latest position written for each stream of [log], as text, by stream */
    suspend fun findPositions(log: String): Map<String, String>

    /**
     * Makes every one of [changes], or none of them, so a reader never sees part of them
     *
     * @throws IllegalStateException if a log's stream it's fenced for has been claimed with a later
     * epoch since, because the writer no longer owns it, and must stop writing it
     */
    suspend fun write(changes: StoreChanges)

    /** Takes [log]'s [stream] over, returning an epoch later than any it has been claimed with before */
    suspend fun claim(log: String, stream: String): Long

    /** The epoch that [log]'s [stream] was last claimed with, or 0 if it never has been */
    suspend fun findEpoch(log: String, stream: String): Long
}
