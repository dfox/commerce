package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getOrElse
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.infrastructure.avro.RemoteAvro
import io.dfox.commerce.infrastructure.cluster.ClusterNodes
import io.dfox.commerce.infrastructure.cluster.NodeAnswer
import io.dfox.commerce.infrastructure.messaging.SaveTimings.Step
import io.dfox.commerce.infrastructure.store.Store
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass
import kotlin.reflect.safeCast
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * A repository whose aggregates are saved as events in a topic, which is the record of truth, and
 * whose copy of them is kept in a [store], so that it needn't fit in memory and survives a
 * restart. Reads go to the store, once it has caught up with the topic.
 *
 * Only the topic's projection writes what the topic holds to the store. It reads the topic in
 * order from where the store says it got to, applies a batch of events at a time with [apply],
 * having read what they need with [readAhead], and writes each batch with the positions it reached
 * in one go, so the store never holds part of a batch, and its positions only move forward. A
 * batch is written when nothing more is ready, or once it has [flushEvery] events. A crash between
 * batches costs nothing: the next start reads the topic from the last batch written. A repository
 * may also keep what it works out from the store, such as a cart's snapshot, holding the
 * aggregate's lock.
 *
 * A save holds its aggregate's lock while it checks the change against the store, records its
 * event, and waits for the projection to write it, so the next read sees it and saves to the same
 * aggregate take turns. Saves that wait together share one run of the projection.
 *
 * On a node that shares the store with others, the projection reads and writes only the streams
 * that [AggregateLog.ownership] says this node owns, and fences every write with the epoch the node
 * claimed each with when it took it over, under [StoreClaims.LOG]. A node that has lost a stream
 * without knowing, such as one that was paused, has its write refused, and its positions are read
 * again from the store when its streams change. See docs/cluster.md.
 *
 * A read takes the store as it is, since every save has written its event there before it returns,
 * once the node has projected its streams the first time it's used. A handler's read, under
 * [CaughtUpReads], runs the projection first, so it sees every event the topic had when it was
 * asked. Another context can hear of a change before this copy has its event, since a translator
 * reads the topic too, and its handler would otherwise read a copy that doesn't show it yet. Reads
 * waiting together share a run, as saves do.
 *
 * If recording or projecting fails, or the caller stops waiting, the topic may have the event
 * while the store doesn't, so that aggregate can't be trusted until the projection has run again,
 * which happens before it's next used.
 *
 * How long each step of a save takes is recorded in [AggregateLog.timings], so a load test can see
 * which one a slow save waits on.
 */
abstract class EventSourcedRepository<K : Any, E : Any>(
    protected val aggregates: AggregateLog<E>,
    protected val store: Store,
    protected val keyOf: (E) -> K,
    private val flushEvery: Int = FLUSH_EVERY
) {
    private val locks = StripedLocks()

    private val unsure: MutableSet<K> = ConcurrentHashMap.newKeySet()

    private val projecting = Mutex()

    private val timings: SaveTimings
        get() = aggregates.timings

    // The saves other nodes may send this one, by path, from [saves]
    private val ownerRequests = mutableMapOf<String, suspend (ByteArray) -> NodeAnswer>()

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

    // The streams this node owned when [positions] were read, which are read again when they change
    @Volatile
    private var positionsOwned: Map<String, Long>? = null

    /** Adds what [event] changes to [batch], reading the state it changes through [batch] */
    protected abstract suspend fun apply(event: E, batch: StoreBatch)

    /**
     * Reads into [batch] in one request what applying [events] will find, so that a batch doesn't
     * wait on the store once for each event. Anything left out is still found, one value at a time.
     */
    protected open suspend fun readAhead(events: List<E>, batch: StoreBatch) = Unit

    /**
     * Runs [block], for a read that needs no lock. Under [CaughtUpReads], the store catches up with
     * the topic first, and the nodes that own the streams this one doesn't catch up their copies.
     */
    protected suspend fun <T> read(block: suspend () -> T): T {
        if (catchingUp()) {
            project()
            catchUpOthers(aggregates.log.streams())
        }
        else {
            load()
        }
        return block()
    }

    /**
     * Runs [block], for a read of one aggregate, once the store's copy of it can be trusted. Under
     * [CaughtUpReads], the store catches up with the topic first, or if another node owns the
     * aggregate, that node catches up its copy.
     */
    protected suspend fun <T> read(key: K, block: suspend () -> T): T {
        val stream = aggregates.log.streamOfKey(key.toString())
        if (aggregates.ownership.owns(stream)) {
            if (catchingUp()) {
                project()
            }
            else {
                load()
            }
            if (key in unsure) {
                withLock(key) {}
            }
        }
        else if (catchingUp()) {
            catchUpOthers(listOf(stream))
        }
        return block()
    }

    private suspend fun catchingUp(): Boolean =
        currentCoroutineContext()[CaughtUpReads] != null

    /**
     * An ID from [random] whose aggregate goes to the same stream as [key], so that it's kept with
     * whatever else has that key, such as a cart's checkouts with the cart. Then one node saves
     * them all, so a lookup by [key] has one writer, and a check across them needs no other node.
     * About one ID in as many as the log has streams does, so it takes a few tries.
     */
    protected fun <I : Any> idWith(key: String, random: () -> I): I {
        val stream = aggregates.log.streamOfKey(key)
        return generateSequence(random).first { id -> aggregates.log.streamOfKey(id.toString()) == stream }
    }

    /** Has the nodes that own whichever of [streams] this one doesn't catch up their copies of them */
    private suspend fun catchUpOthers(streams: Collection<String>) {
        val nodes = aggregates.nodes ?: return
        val others = streams.filterNot { aggregates.ownership.owns(it) }
        if (others.isNotEmpty()) {
            nodes.sendToOwners(others, catchUpPath)
        }
    }

    private val catchUpPath: String
        get() = "catch-up/${aggregates.log.name}"

    /**
     * What this repository answers other nodes, by path: catching up its copy of the streams it
     * owns, and whatever a repository adds, such as saving an event it owns
     */
    open val requests: Map<String, suspend (ByteArray) -> NodeAnswer>
        get() = mapOf<String, suspend (ByteArray) -> NodeAnswer>(catchUpPath to { body -> catchUp(ClusterNodes.decodeStreams(body)) }) +
            ownerRequests

    /** Brings this node's copy of [streams] up to the topic's end, if it owns every one of them */
    private suspend fun catchUp(streams: List<String>): NodeAnswer =
        if (streams.all { aggregates.ownership.owns(it) }) {
            project()
            NodeAnswer.Done()
        }
        else {
            NodeAnswer.NotOwner
        }

    /** [saves] for a save whose only answer is that it was made, or what the owner refused */
    protected fun <R : Any, F : DomainError> saves(
        name: String,
        keyOf: (R) -> K,
        encode: (R) -> ByteArray,
        decode: (ByteArray) -> Result<R, EventDecodeFailed>,
        family: KClass<F>,
        save: suspend (R) -> Result<Unit, F>
    ): Saves<K, R, Unit, F> =
        saves(
            name,
            keyOf,
            encode,
            decode,
            encodeAnswer = { ByteArray(0) },
            decodeAnswer = { Ok(Unit) },
            family,
            save
        )

    /**
     * A kind of save that only the node owning its key's stream may make, such as a change to a
     * product's stock, which [saving] sends to that node. [encode] and [decode] carry its request
     * there, and [encodeAnswer] and [decodeAnswer] carry the answer back. What the owner refused is
     * read back as one of [family], so a caller sees the same error wherever it's saved.
     *
     * The owner makes a save that another node sent with [save], the repository's own method that
     * calls [saving], just as a save made there would. Its path is registered here, so a
     * repository can't save on one node and forget to answer the others.
     */
    protected fun <R : Any, T, F : DomainError> saves(
        name: String,
        keyOf: (R) -> K,
        encode: (R) -> ByteArray,
        decode: (ByteArray) -> Result<R, EventDecodeFailed>,
        encodeAnswer: (T) -> ByteArray,
        decodeAnswer: (ByteArray) -> Result<T, EventDecodeFailed>,
        family: KClass<F>,
        save: suspend (R) -> Result<T, F>
    ): Saves<K, R, T, F> {
        val saves = Saves(path = "$name/${aggregates.log.name}", keyOf, encode, decodeAnswer, family)
        ownerRequests[saves.path] = { body ->
            val request = decode(body).getOrElse { error ->
                throw IllegalStateException("A save sent to ${saves.path} can't be read: ${error.reason}")
            }
            // Checked here first, so that a stream that has moved since is answered as not owned, rather than sent on
            if (!aggregates.ownership.owns(streamOf(saves, request))) {
                NodeAnswer.NotOwner
            }
            else {
                save(request).mapBoth(
                    success = { answer -> NodeAnswer.Done(encodeAnswer(answer)) },
                    failure = { error -> NodeAnswer.Refused(RemoteAvro.encodeRefusal(error)) }
                )
            }
        }
        return saves
    }

    /**
     * Runs [block], which checks and records [request], as the only save of its key anywhere, so
     * nothing can change what it checked before it records.
     *
     * If this node owns the key's stream, [block] runs here holding the key's lock. Otherwise
     * [request] is sent to the node that does, whose own save runs the block there, and its answer,
     * or what it refused, is read back as [saves] says.
     */
    protected suspend fun <R : Any, T, F : DomainError> saving(
        saves: Saves<K, R, T, F>,
        request: R,
        block: suspend () -> Result<T, F>
    ): Result<T, F> {
        val nodes = aggregates.nodes
        val stream = streamOf(saves, request)
        if (nodes == null || aggregates.ownership.owns(stream)) {
            return withLock(saves.keyOf(request), block)
        }
        val reply = timings.time(aggregates.log.name, Step.SENT) { nodes.send(stream, saves.path, saves.encode(request)) }
        return when (reply) {
            is NodeReply.Done -> Ok(answerOf(reply.body, saves))
            is NodeReply.Refused -> Err(refusalOf(reply.body, saves.family))
        }
    }

    private fun <R : Any> streamOf(saves: Saves<K, R, *, *>, request: R): String =
        aggregates.log.streamOfKey(saves.keyOf(request).toString())

    /** The answer the owner sent back, which it wrote, so one that can't be read is a bug */
    private fun <T> answerOf(body: ByteArray, saves: Saves<K, *, T, *>): T =
        saves.decodeAnswer(body).getOrElse { error ->
            throw IllegalStateException("The answer from ${saves.path} can't be read: ${error.reason}")
        }

    /**
     * Runs [block] with [key]'s lock held, as a save must, once the store's copy of it can be
     * trusted. A stream this node has taken over since the projection last ran may be missing an
     * event that its last owner saved without projecting, so the projection runs again first, or
     * a save could pass its version check against an older copy.
     */
    protected suspend fun <T> withLock(key: K, block: suspend () -> T): T {
        load()
        val asked = TimeSource.Monotonic.markNow()
        return locks.withLock(key) {
            timings.record(aggregates.log.name, Step.LOCK, asked.elapsedNow())
            if (key in unsure || aggregates.ownership.owned() != positionsOwned) {
                project()
                unsure.remove(key)
            }
            block()
        }
    }

    /** Records [event], and returns once the store has it. Its aggregate's lock must be held. */
    protected suspend fun record(event: E) {
        try {
            val position = timings.time(aggregates.log.name, Step.WRITE) { aggregates.record(event) }
            timings.time(aggregates.log.name, Step.PROJECTION) { projectThrough(position) }
        } catch (e: Exception) {
            // Cancellation included, since the event can be in the topic without the store having it
            unsure.add(keyOf(event))
            throw e
        }
    }

    /**
     * Runs the projection until it has written [position]. A log can say it has a record a moment
     * before a reader sees it, as Kafka commits a transaction before every partition shows it, so
     * a run can stop just short of it, and is run again until it gets there. A node projects only
     * the streams it owns, so if [position]'s stream has moved to another node meanwhile, as it can
     * while nodes join, this one can never get there, and says so at once.
     *
     * @throws StreamMoved if the stream moved before the projection got there
     */
    private suspend fun projectThrough(position: LogPosition) {
        withTimeoutOrNull(PROJECTION_WAIT) {
            project()
            while (positions?.any { it.reaches(position) } != true) {
                if (!aggregates.ownership.owns(position.stream)) {
                    throw StreamMoved(aggregates.log.name, position.stream)
                }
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
        val waiting = TimeSource.Monotonic.markNow()
        projecting.withLock {
            timings.record(aggregates.log.name, Step.TURN, waiting.elapsedNow())
            if (ended > asked) {
                return
            }
            begun += 1
            val started = TimeSource.Monotonic.markNow()
            try {
                projectAll()
            } catch (e: Exception) {
                // Cancellation included. A run goes on in whichever caller began it, so it ends when that caller stops waiting.
                timings.record(aggregates.log.name, Step.ABANDONED, started.elapsedNow())
                // A failed write may or may not have reached the store, so read where it got to again
                positions = null
                throw e
            }
            timings.record(aggregates.log.name, Step.RUN, started.elapsedNow())
            ended = begun
        }
    }

    private suspend fun projectAll() {
        val log = aggregates.log
        val owned = aggregates.ownership.owned()
        if (owned != positionsOwned) {
            // Another node may have moved a stream on since this one last owned it
            positions = null
            positionsOwned = owned
        }
        val owns = { stream: String -> owned == null || stream in owned }
        val from = positions ?: store.findPositions(log.name).values.map(log::positionOf).filter { owns(it.stream) }
        val reached = from.associateByTo(mutableMapOf()) { it.stream }
        val records = mutableListOf<LogRecord<E>>()
        val started = TimeSource.Monotonic.markNow()
        // How long the run spent on its batches, so the rest is what reading the topic took
        var batches = Duration.ZERO
        log.readAll(from, owns).collect { record ->
            records.add(record)
            if (records.size >= flushEvery) {
                batches += applyAndWrite(records, reached, owned)
                records.clear()
            }
        }
        if (records.isNotEmpty()) {
            batches += applyAndWrite(records, reached, owned)
        }
        timings.record(log.name, Step.READ_TOPIC, started.elapsedNow() - batches)
        positions = reached.values.toList()
    }

    /**
     * Applies [records] as one batch, reading ahead what they need, and writes it with the positions
     * [reached]. Returns how long that took.
     */
    private suspend fun applyAndWrite(
        records: List<LogRecord<E>>,
        reached: MutableMap<String, LogPosition>,
        owned: Map<String, Long>?
    ): Duration {
        val started = TimeSource.Monotonic.markNow()
        val batch = StoreBatch(store)
        val events = records.map(::eventOf)
        readAhead(events, batch)
        records.zip(events).forEach { (record, event) ->
            apply(event, batch)
            reached[record.position.stream] = record.position
        }
        val applied = started.elapsedNow()
        timings.record(aggregates.log.name, Step.APPLY, applied)
        write(batch, reached.values, owned)
        val took = started.elapsedNow()
        timings.record(aggregates.log.name, Step.WRITE_STORE, took - applied)
        return took
    }

    /** Writes [batch] with the positions it [reached], fenced for each stream if this node shares the store */
    private suspend fun write(batch: StoreBatch, reached: Collection<LogPosition>, owned: Map<String, Long>?) {
        val log = aggregates.log.name
        val changes = batch.changes()
        reached.forEach { position ->
            changes.position(log, position.stream, position.encoded())
            owned?.get(position.stream)?.let { epoch -> changes.fence(StoreClaims.LOG, position.stream, epoch) }
        }
        store.write(changes)
        positions = reached.toList()
    }

    /** The application wrote every event in the topic, so one it can't read means the topic is corrupt */
    private fun eventOf(record: LogRecord<E>): E =
        record.event.getOrElse { error ->
            throw IllegalStateException("${record.log} ${record.position} can't be read: ${error.reason}")
        }

    /** How a kind of save, declared with [saves], is sent to its owner and answered */
    class Saves<K : Any, R : Any, T, F : DomainError> internal constructor(
        internal val path: String,
        internal val keyOf: (R) -> K,
        internal val encode: (R) -> ByteArray,
        internal val decodeAnswer: (ByteArray) -> Result<T, EventDecodeFailed>,
        internal val family: KClass<F>
    )

    companion object {
        const val FLUSH_EVERY = 100

        /**
         * What another node refused, as one of [family], which is all a save can refuse
         *
         * @throws IllegalStateException if it can't be read, or isn't one of [family], which indicates a bug
         */
        fun <F : DomainError> refusalOf(body: ByteArray, family: KClass<F>): F {
            val error = RemoteAvro.decodeRefusal(body).getOrElse { error ->
                throw IllegalStateException("A refusal from another node can't be read: ${error.reason}")
            }
            return family.safeCast(error) ?: throw IllegalStateException("Another node refused with $error, which isn't a ${family.simpleName}")
        }

        /** How long a save waits for its event to be readable, which is a moment on a healthy log */
        val PROJECTION_WAIT = 10.seconds

        private val PROJECTION_RETRY = 10.milliseconds
    }
}
