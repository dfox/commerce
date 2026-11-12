package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrElse
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.infrastructure.avro.AvroCodec
import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.avro.RemoteAvro
import io.dfox.commerce.infrastructure.cluster.ClusterNodes
import io.dfox.commerce.infrastructure.cluster.NodeAnswer
import io.dfox.commerce.infrastructure.store.Store
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass
import kotlin.reflect.safeCast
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
 * On a node that shares the store with others, the projection reads and writes only the streams
 * that [AggregateLog.ownership] says this node owns, and claims each one in the store the first
 * time it writes it after taking it over, fencing every write with the epoch the claim gave it. A
 * node that has lost a stream without knowing, such as one that was paused, has its write refused,
 * and its positions are read again from the store when its streams change. See docs/cluster.md.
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

    // The streams this node owned when [positions] were read, which are read again when they change
    @Volatile
    private var positionsOwned: Map<String, Long>? = null

    // The epoch each owned stream was claimed with, and the number the node took it over as, so a
    // stream is claimed again only when it's taken over again. Only touched under [projecting].
    private val claims = mutableMapOf<String, Pair<Long, Long>>()

    /** Adds what [event] changes to [batch], reading the state it changes through [batch] */
    protected abstract suspend fun apply(event: E, batch: StoreBatch)

    /**
     * Runs [block] once the store has caught up with the topic, for a read that needs no lock. The
     * nodes that own the streams this one doesn't catch up their copies of them first.
     */
    protected suspend fun <T> read(block: suspend () -> T): T {
        project()
        catchUpOthers(aggregates.log.streams())
        return block()
    }

    /**
     * Runs [block] once the store has caught up with the topic, for a read of one aggregate, which
     * waits for the store to catch up again first if it can't be trusted. If another node owns the
     * aggregate, that node catches up its copy first.
     */
    protected suspend fun <T> read(key: K, block: suspend () -> T): T {
        val stream = aggregates.log.streamOfKey(key.toString())
        if (aggregates.ownership.owns(stream)) {
            project()
            if (key in unsure) {
                withLock(key) {}
            }
        }
        else {
            catchUpOthers(listOf(stream))
        }
        return block()
    }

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

    private val savePath: String
        get() = "save/${aggregates.log.name}"

    /**
     * Saves [event] with [here] if this node owns its stream, or sends it to the node that does,
     * whose copy of this repository saves it there, and reads what it refused back as one of
     * [family]. [mapping] writes the event as it's sent.
     */
    protected suspend fun <F : DomainError> saveAtOwner(
        event: E,
        mapping: AvroMapping<E>,
        family: KClass<F>,
        here: suspend () -> Result<Unit, F>
    ): Result<Unit, F> {
        val nodes = aggregates.nodes
        val stream = aggregates.log.streamOf(event)
        if (nodes == null || aggregates.ownership.owns(stream)) {
            return here()
        }
        return when (val reply = nodes.send(stream, savePath, AvroCodec.encodeValue(mapping.toAvro(event)))) {
            is NodeReply.Done -> Ok(Unit)
            is NodeReply.Refused -> Err(refusalOf(reply.body, family))
        }
    }

    /**
     * What this repository answers other nodes, by path: catching up its copy of the streams it
     * owns, and whatever a repository adds, such as saving an event it owns, with [saveRequest]
     */
    open val requests: Map<String, suspend (ByteArray) -> NodeAnswer>
        get() = mapOf(catchUpPath to { body -> catchUp(ClusterNodes.decodeStreams(body)) })

    /**
     * The request that saves an event another node sent, written by [mapping], with [here], if this
     * node owns its stream
     */
    protected fun saveRequest(
        mapping: AvroMapping<E>,
        here: suspend (E) -> Result<Unit, DomainError>
    ): Map<String, suspend (ByteArray) -> NodeAnswer> =
        mapOf(
            savePath to { body ->
                val event = AvroCodec.decodeValue(body).andThen(mapping::fromAvro).getOrElse { error ->
                    throw IllegalStateException("A save sent for ${aggregates.log.name} can't be read: ${error.reason}")
                }
                if (aggregates.ownership.owns(aggregates.log.streamOf(event))) {
                    here(event).mapBoth(
                        success = { NodeAnswer.Done() },
                        failure = { error -> NodeAnswer.Refused(RemoteAvro.encodeRefusal(error)) }
                    )
                }
                else {
                    NodeAnswer.NotOwner
                }
            }
        )

    /** Brings this node's copy of [streams] up to the topic's end, if it owns every one of them */
    private suspend fun catchUp(streams: List<String>): NodeAnswer =
        if (streams.all { aggregates.ownership.owns(it) }) {
            project()
            NodeAnswer.Done()
        }
        else {
            NodeAnswer.NotOwner
        }

    /**
     * Runs [block] with [key]'s lock held, as a save must, once the store's copy of it can be
     * trusted. A stream this node has taken over since the projection last ran may be missing an
     * event that its last owner saved without projecting, so the projection runs again first, or
     * a save could pass its version check against an older copy.
     */
    protected suspend fun <T> withLock(key: K, block: suspend () -> T): T {
        load()
        return locks.withLock(key) {
            if (key in unsure || aggregates.ownership.owned() != positionsOwned) {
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
        val owned = aggregates.ownership.owned()
        if (owned != positionsOwned) {
            // Another node may have moved a stream on since this one last owned it
            positions = null
            positionsOwned = owned
        }
        val owns = { stream: String -> owned == null || stream in owned }
        val from = positions ?: store.findPositions(log.name).values.map(log::positionOf).filter { owns(it.stream) }
        val reached = from.associateByTo(mutableMapOf()) { it.stream }
        var batch = StoreBatch(store)
        var size = 0
        log.readAll(from, owns).collect { record ->
            apply(eventOf(record), batch)
            reached[record.position.stream] = record.position
            size += 1
            if (size >= flushEvery) {
                write(batch, reached.values, owned)
                batch = StoreBatch(store)
                size = 0
            }
        }
        if (size > 0) {
            write(batch, reached.values, owned)
        }
        positions = reached.values.toList()
    }

    /** Writes [batch] with the positions it [reached], fenced for each stream if this node shares the store */
    private suspend fun write(batch: StoreBatch, reached: Collection<LogPosition>, owned: Map<String, Long>?) {
        val log = aggregates.log.name
        val changes = batch.changes()
        reached.forEach { position ->
            changes.position(log, position.stream, position.encoded())
            owned?.get(position.stream)?.let { takenOver -> changes.fence(log, position.stream, epochOf(position.stream, takenOver)) }
        }
        store.write(changes)
        positions = reached.toList()
    }

    /** The epoch that [stream] was claimed with since this node took it over as [takenOver], claiming it if it hasn't been */
    private suspend fun epochOf(stream: String, takenOver: Long): Long {
        claims[stream]?.let { (claimedAs, epoch) ->
            if (claimedAs == takenOver) {
                return epoch
            }
        }
        val epoch = store.claim(aggregates.log.name, stream)
        claims[stream] = takenOver to epoch
        return epoch
    }

    /** The application wrote every event in the topic, so one it can't read means the topic is corrupt */
    private fun eventOf(record: LogRecord<E>): E =
        record.event.getOrElse { error ->
            throw IllegalStateException("${record.log} ${record.position} can't be read: ${error.reason}")
        }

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
