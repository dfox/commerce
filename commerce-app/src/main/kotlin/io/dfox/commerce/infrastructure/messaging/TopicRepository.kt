package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.getOrElse
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * A repository whose aggregates are saved as events in a topic, which is the record of truth. What
 * it holds in memory is a copy, built from the topic the first time it's used, and changed only
 * once the topic has an event.
 *
 * A save holds its aggregate's lock while it checks the change against the copy and waits for the
 * topic to take the event, so saves to the same aggregate take turns and others don't wait. Only
 * one copy of the application may write, since the topic itself can't refuse a stale event.
 *
 * If recording fails, or the caller stops waiting, the topic may or may not have the event, so
 * that aggregate's copy can't be trusted. It's read again from the topic, with its lock held,
 * before it's used again.
 */
abstract class TopicRepository<K : Any, E : Any>(
    protected val aggregates: AggregateLog<E>,
    private val keyOf: (E) -> K
) {
    private val loading = Mutex()

    @Volatile
    private var loaded = false

    private val locks = ConcurrentHashMap<K, Mutex>()

    private val unsure: MutableSet<K> = ConcurrentHashMap.newKeySet()

    /** Changes the copy to include [event], which the topic already has */
    protected abstract fun apply(event: E)

    /** Forgets everything the copy holds about [key], before its events are read again */
    protected abstract fun forget(key: K)

    /** Runs [block] once the copy has been built, for a read that needs no lock */
    protected suspend fun <T> read(block: () -> T): T {
        load()
        return block()
    }

    /**
     * Runs [block] once the copy has been built, for a read of one aggregate, which is read again
     * first if it can't be trusted
     */
    protected suspend fun <T> read(key: K, block: () -> T): T {
        load()
        if (key in unsure) {
            withLock(key) {}
        }
        return block()
    }

    /** Runs [block] with [key]'s lock held, as a save must, once the copy of it can be trusted */
    protected suspend fun <T> withLock(key: K, block: suspend () -> T): T {
        load()
        return locks.computeIfAbsent(key) { Mutex() }.withLock {
            if (key in unsure) {
                reload(key)
            }
            block()
        }
    }

    /**
     * Records [event], with what other logs hear of it, and changes the copy once the topic has
     * it. Its aggregate's lock must be held.
     */
    protected suspend fun record(event: E, alsoPublish: List<Publication<*>> = emptyList()) {
        try {
            aggregates.record(event, alsoPublish)
        } catch (e: Exception) {
            // Cancellation included, since the event can be in the topic without the caller knowing
            unsure.add(keyOf(event))
            throw e
        }
        apply(event)
    }

    private suspend fun load() {
        if (!loaded) {
            loading.withLock {
                if (!loaded) {
                    aggregates.log.readAll().collect { record -> apply(eventOf(record)) }
                    loaded = true
                }
            }
        }
    }

    private suspend fun reload(key: K) {
        forget(key)
        aggregates.log.readAll()
            .map { record -> eventOf(record) }
            .filter { event -> keyOf(event) == key }
            .collect { event -> apply(event) }
        unsure.remove(key)
    }

    /** The application wrote every event in the topic, so one it can't read means the topic is corrupt */
    private fun eventOf(record: LogRecord<E>): E =
        record.event.getOrElse { error ->
            throw IllegalStateException("${record.log} ${record.position} can't be read: ${error.reason}")
        }
}
