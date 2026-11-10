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
 * repository needs, such as a SKU, or a time written so that it sorts. A claim is a key that only
 * one holder can have at a time, such as a SKU that only one product may take.
 */
interface Store {
    suspend fun <V : Any> find(spec: ValueSpec<V>, key: String): V?

    /** The values that [keys] have. A key with none is left out. */
    suspend fun <V : Any> findAll(spec: ValueSpec<V>, keys: Collection<String>): Map<String, V>

    /** Up to [limit] of [index]'s members, in order, after [after], or from the first if it's null */
    suspend fun findMembers(index: String, after: String?, limit: Int): List<String>

    /**
     * Claims [key] among [claims] for [holder], unless another holder has it. Null if [holder] now
     * has it, whether it just claimed it or had it already, or the holder that has it.
     */
    suspend fun claim(claims: String, key: String, holder: String): String?

    /** Gives up [holder]'s claim on [key], if it has it, leaving another holder's alone */
    suspend fun unclaim(claims: String, key: String, holder: String)

    /** The latest position written for each stream of [log], as text, by stream */
    suspend fun findPositions(log: String): Map<String, String>

    /** Makes every one of [changes], or none of them, so a reader never sees part of them */
    suspend fun write(changes: StoreChanges)
}
