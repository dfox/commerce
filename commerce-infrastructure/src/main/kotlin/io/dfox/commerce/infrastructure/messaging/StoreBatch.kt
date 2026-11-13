package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.infrastructure.store.ValueSpec

/**
 * What a batch of a topic's events changes in a store. Reads see what the batch has changed so
 * far, so each event builds on the ones before it, and nothing reaches the store until the batch is
 * written as one. A value changed by several events is written once, as the last one left it.
 *
 * Values the batch's events will need can be read ahead, all at once, so a batch of a hundred events
 * makes one request to the store where it would otherwise make one for each event.
 */
class StoreBatch internal constructor(private val store: Store) {

    /** A value as the batch left it, or null if it was deleted, and how to write that */
    private class Entry(val value: Any?, val write: (StoreChanges) -> Unit)

    private val values = LinkedHashMap<Pair<ValueSpec<*>, String>, Entry>()

    // What was read ahead from the store, with null for a key it doesn't have
    private val readValues = HashMap<Pair<ValueSpec<*>, String>, Any?>()

    // Kept in order, since indexing a member and then removing it isn't the same as the reverse
    private val indexChanges = mutableListOf<(StoreChanges) -> Unit>()

    /** [key]'s value, as the batch has left it so far */
    @Suppress("UNCHECKED_CAST")
    suspend fun <V : Any> find(spec: ValueSpec<V>, key: String): V? {
        val entry = values[spec to key]
        return when {
            entry != null -> entry.value as V?
            (spec to key) in readValues -> readValues[spec to key] as V?
            else -> store.find(spec, key)
        }
    }

    /**
     * Reads [keys] from the store in one request, so that finding them later doesn't read them one
     * at a time. Only the projection writes to the store, so what's read stays current until the
     * batch is written. Keys the batch has already changed or read are left out.
     */
    suspend fun <V : Any> readAhead(spec: ValueSpec<V>, keys: Collection<String>) {
        val unread = keys.filter { key -> (spec to key) !in values && (spec to key) !in readValues }.distinct()
        val found = store.findAll(spec, unread)
        unread.forEach { key -> readValues[spec to key] = found[key] }
    }

    fun <V : Any> put(spec: ValueSpec<V>, key: String, value: V) {
        values[spec to key] = Entry(value) { changes -> changes.put(spec, key, value) }
    }

    fun delete(spec: ValueSpec<*>, key: String) {
        values[spec to key] = Entry(null) { changes -> changes.delete(spec, key) }
    }

    fun index(index: String, member: String) {
        indexChanges.add { changes -> changes.index(index, member) }
    }

    fun unindex(index: String, member: String) {
        indexChanges.add { changes -> changes.unindex(index, member) }
    }

    /** Adds [member] to [index] if [present], or takes it out if not */
    fun index(index: String, member: String, present: Boolean) {
        if (present) {
            index(index, member)
        }
        else {
            unindex(index, member)
        }
    }

    /** Everything the batch changed, as changes for the store to make together */
    internal fun changes(): StoreChanges {
        val changes = StoreChanges()
        values.values.forEach { it.write(changes) }
        indexChanges.forEach { it(changes) }
        return changes
    }
}
