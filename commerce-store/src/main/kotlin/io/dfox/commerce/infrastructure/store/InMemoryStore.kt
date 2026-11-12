package io.dfox.commerce.infrastructure.store

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListSet

/**
 * A store in memory, for tests and for running without a server. Values are kept as they are,
 * since nothing outside the process reads them. Changes are made under one lock, and reads take it
 * too, so a reader never sees part of a write, as a server's transaction promises.
 */
class InMemoryStore : Store {

    private val lock = Mutex()

    private val values = ConcurrentHashMap<String, ConcurrentHashMap<String, Any>>()

    // Ordered by UTF-8 bytes, as Redis orders a sorted set's members when their scores are equal
    private val indexes = ConcurrentHashMap<String, ConcurrentSkipListSet<String>>()

    private val positions = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

    // The latest epoch each log's stream was claimed with
    private val epochs = ConcurrentHashMap<Pair<String, String>, Long>()

    @Suppress("UNCHECKED_CAST")
    override suspend fun <V : Any> find(spec: ValueSpec<V>, key: String): V? =
        lock.withLock { values[spec.name]?.get(key) as V? }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <V : Any> findAll(spec: ValueSpec<V>, keys: Collection<String>): Map<String, V> =
        lock.withLock {
            val kept = values[spec.name] ?: return@withLock emptyMap()
            keys.mapNotNull { key -> kept[key]?.let { key to it as V } }.toMap()
        }

    override suspend fun findMembers(index: String, after: String?, limit: Int): List<String> =
        lock.withLock {
            val members = indexes[index] ?: return@withLock emptyList()
            val from = if (after == null) members else members.tailSet(after, false)
            from.take(limit)
        }

    override suspend fun findPositions(log: String): Map<String, String> =
        lock.withLock { positions[log]?.toMap().orEmpty() }

    override suspend fun claim(log: String, stream: String): Long =
        lock.withLock { epochs.merge(log to stream, 1L, Long::plus) ?: 1L }

    override suspend fun findEpoch(log: String, stream: String): Long =
        lock.withLock { epochs[log to stream] ?: 0L }

    override suspend fun write(changes: StoreChanges) {
        lock.withLock {
            changes.changes.filterIsInstance<StoreChanges.Change.Fence>().forEach { fence ->
                val latest = epochs[fence.log to fence.stream] ?: 0L
                if (latest > fence.epoch) {
                    throw IllegalStateException("${fence.log} ${fence.stream} was claimed with epoch $latest, after this write's ${fence.epoch}")
                }
            }
            changes.changes.forEach { change ->
                when (change) {
                    is StoreChanges.Change.Put<*> -> values.getOrPut(change.spec.name) { ConcurrentHashMap() }[change.key] = change.value
                    is StoreChanges.Change.Delete -> {
                        val _ = values[change.spec.name]?.remove(change.key)
                    }
                    is StoreChanges.Change.Index -> {
                        val _ = indexes.getOrPut(change.index) { ConcurrentSkipListSet(BY_UTF8) }.add(change.member)
                    }
                    is StoreChanges.Change.Unindex -> {
                        val _ = indexes[change.index]?.remove(change.member)
                    }
                    is StoreChanges.Change.Position ->
                        positions.getOrPut(change.log) { ConcurrentHashMap() }[change.stream] = change.position
                    // Checked before anything was changed
                    is StoreChanges.Change.Fence -> {}
                }
            }
        }
    }

    private companion object {
        val BY_UTF8 = Comparator<String> { a, b -> java.util.Arrays.compareUnsigned(a.toByteArray(), b.toByteArray()) }
    }
}
