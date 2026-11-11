package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.infrastructure.store.Store
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A repository whose aggregates are saved as events in a topic, which is the record of truth, and
 * whose copy of them is kept in a [store], so that it needn't fit in memory and survives a
 * restart. Reads go to the store, once it has caught up with the topic.
 *
 * Only the topic's projection writes what the topic holds to the store. It reads the topic in
 * order from where the store says it got to, applies a batch of events at a time with [apply], and
 * writes each batch with the positions it reached in one go, so the store never holds part of a
 * batch, and its positions only move forward. A batch is written when nothing more is ready, or
 * once it has [flushEvery] events. A crash between batches costs nothing: the next start reads the
 * topic from the last batch written. A repository may also keep what it works out from the store,
 * such as a cart's snapshot, holding the aggregate's lock.
 *
 * A save holds its aggregate's lock while it checks the change against the store, records its
 * event, and waits for the projection to write it, so the next read sees it and saves to the same
 * aggregate take turns. Saves that wait together share one run of the projection. Only one copy of
 * the application may write, since the topic itself can't refuse a stale event.
 *
 * A read runs the projection first too, so it sees every event the topic had when it was asked,
 * not only those saved by this repository. A save publishes to other logs before its own copy has
 * its event, so another context can hear of the change straight away, and its handler would
 * otherwise read a copy that doesn't show it yet. Reads waiting together share a run, as saves do.
 *
 * If recording or projecting fails, or the caller stops waiting, the topic may have the event
 * while the store doesn't, so that aggregate can't be trusted until the projection has run again,
 * which happens before it's next used.
 */
abstract class EventSourcedRepository<K : Any, E : Any>(
    protected val aggregates: AggregateLog<E>,
    protected val store: Store,
    private val keyOf: (E) -> K,
    private val flushEvery: Int = FLUSH_EVERY
) {
    private val locks = StripedLocks()

    private val unsure: MutableSet<K> = ConcurrentHashMap.newKeySet()

    private val projecting = Mutex()

    // How many runs of the projection have begun and ended. Each run begins and ends under
    // [projecting], so they only differ while one is running.
    @Volatile
    private var begun = 0L

    @Volatile
    private var ended = 0L

    // Where the store's copy has got to in each stream, once read from the store. Only changed
    // under [projecting], and null when a failed write leaves it unknown.
    @Volatile
    private var positions: List<LogPosition>? = null

    /** Adds what [event] changes to [batch], reading the state it changes through [batch] */
    protected abstract suspend fun apply(event: E, batch: StoreBatch)

    /** Runs [block] once the store has caught up with the topic, for a read that needs no lock */
    protected suspend fun <T> read(block: suspend () -> T): T {
        project()
        return block()
    }

    /**
     * Runs [block] once the store has caught up with the topic, for a read of one aggregate, which
     * waits for the store to catch up again first if it can't be trusted
     */
    protected suspend fun <T> read(key: K, block: suspend () -> T): T {
        project()
        if (key in unsure) {
            withLock(key) {}
        }
        return block()
    }

    /** Runs [block] with [key]'s lock held, as a save must, once the store's copy of it can be trusted */
    protected suspend fun <T> withLock(key: K, block: suspend () -> T): T {
        load()
        return locks.withLock(key) {
            if (key in unsure) {
                project()
                unsure.remove(key)
            }
            block()
        }
    }

    /**
     * Records [event], with what other logs hear of it, and returns once the store has it. Its
     * aggregate's lock must be held.
     */
    protected suspend fun record(event: E, alsoPublish: List<Publication<*>> = emptyList()) {
        try {
            projectThrough(aggregates.record(event, alsoPublish))
        } catch (e: Exception) {
            // Cancellation included, since the event can be in the topic without the store having it
            unsure.add(keyOf(event))
            throw e
        }
    }

    /**
     * Runs the projection until it has written [position]. A log can say it has a record a moment
     * before a reader sees it, as Kafka commits a transaction before every partition shows it, so
     * a run can stop just short of it, and is run again until it gets there.
     */
    private suspend fun projectThrough(position: LogPosition) {
        withTimeoutOrNull(PROJECTION_WAIT) {
            project()
            while (positions?.any { it.reaches(position) } != true) {
                delay(PROJECTION_RETRY)
                project()
            }
        } ?: throw IllegalStateException("${aggregates.log.name} didn't show $position within $PROJECTION_WAIT")
    }

    private suspend fun load() {
        if (ended == 0L) {
            project()
        }
    }

    /**
     * Returns once the store holds every event the topic had when this was called. A run that
     * began after the call reads them all, so if one has already ended while this waited, there's
     * nothing left to do.
     */
    private suspend fun project() {
        val asked = begun
        projecting.withLock {
            if (ended > asked) {
                return
            }
            begun += 1
            try {
                projectAll()
            } catch (e: Exception) {
                // A failed write may or may not have reached the store, so read where it got to again
                positions = null
                throw e
            }
            ended = begun
        }
    }

    private suspend fun projectAll() {
        val log = aggregates.log
        val from = positions ?: store.findPositions(log.name).values.map(log::positionOf)
        val reached = from.associateByTo(mutableMapOf()) { it.stream }
        var batch = StoreBatch(store)
        var size = 0
        log.readAll(from).collect { record ->
            apply(eventOf(record), batch)
            reached[record.position.stream] = record.position
            size += 1
            if (size >= flushEvery) {
                write(batch, reached.values)
                batch = StoreBatch(store)
                size = 0
            }
        }
        if (size > 0) {
            write(batch, reached.values)
        }
        positions = reached.values.toList()
    }

    private suspend fun write(batch: StoreBatch, reached: Collection<LogPosition>) {
        val changes = batch.changes()
        reached.forEach { position -> changes.position(aggregates.log.name, position.stream, position.encoded()) }
        store.write(changes)
        positions = reached.toList()
    }

    /** The application wrote every event in the topic, so one it can't read means the topic is corrupt */
    private fun eventOf(record: LogRecord<E>): E =
        record.event.getOrElse { error ->
            throw IllegalStateException("${record.log} ${record.position} can't be read: ${error.reason}")
        }

    companion object {
        const val FLUSH_EVERY = 100

        /** How long a save waits for its event to be readable, which is a moment on a healthy log */
        val PROJECTION_WAIT = 10.seconds

        private val PROJECTION_RETRY = 10.milliseconds
    }
}
