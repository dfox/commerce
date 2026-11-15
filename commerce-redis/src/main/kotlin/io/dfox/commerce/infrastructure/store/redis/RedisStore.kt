package io.dfox.commerce.infrastructure.store.redis

import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.infrastructure.store.StoreCodec
import io.dfox.commerce.infrastructure.store.ValueSpec
import io.lettuce.core.KeyScanCursor
import io.lettuce.core.Limit
import io.lettuce.core.ScanArgs
import io.lettuce.core.Range
import io.lettuce.core.RedisClient
import io.lettuce.core.ZRange
import io.lettuce.core.api.StatefulRedisConnection
import io.lettuce.core.api.async.RedisAsyncCommands
import io.lettuce.core.codec.ByteArrayCodec
import io.lettuce.core.codec.RedisCodec
import io.lettuce.core.codec.StringCodec
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext

/**
 * A store on Redis. Each kind of value is written with its codec in [codecs], under a key of its
 * own, an index is a sorted set whose members all score 0, so Redis orders them by their bytes, and
 * each log's positions are a hash by stream.
 *
 * A write is one transaction, and a transaction holds its connection until it's done, so the store
 * keeps [writers] connections for writing apart from the one for reading. A write uses whichever is
 * free, and only waits when they're all busy, so one repository's write doesn't wait for another's.
 * Writes that must keep their order already do, since each waits for the one before it to be made.
 * Each log's stream's latest
 * epoch is a counter that a claim increments. A fenced write watches the counters of its streams,
 * checks them, and then makes its changes, so a claim that lands in between discards it, and it
 * checks again. Redis answers a connection's commands in order, so a write sends WATCH with the
 * check, and MULTI with the changes and EXEC, and waits for Redis twice rather than at every step.
 * Under load each wait was also a wait for a thread, so this halved how long a write took.
 *
 * A transaction that has begun always ends, by EXEC or DISCARD, since one left open would leave
 * the connection inside it, and Redis would refuse every write after it.
 */
class RedisStore(
    config: RedisConfig,
    codecs: List<StoreCodec<*>>,
    writers: Int = WRITERS
) : Store, AutoCloseable {

    private val prefix = config.prefix

    private val codecs = codecs.associateBy { it.spec.name }

    private val client = RedisClient.create(config.url)

    // Keys are text, and everything else bytes, since values are written by their codecs
    private val codec = RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE)

    private val connection: StatefulRedisConnection<String, ByteArray> = client.connect(codec)

    private val writerConnections: List<StatefulRedisConnection<String, ByteArray>> = List(writers) { client.connect(codec) }

    // The connections for writing that are free, which a write takes and gives back
    private val freeWriters = Channel<StatefulRedisConnection<String, ByteArray>>(writers).apply {
        writerConnections.forEach { val _ = trySend(it) }
    }

    private val commands = connection.async()

    override suspend fun <V : Any> find(spec: ValueSpec<V>, key: String): V? =
        commands.get(valueKey(spec, key)).await()?.let { codecOf(spec).decode(it) }

    override suspend fun <V : Any> findAll(spec: ValueSpec<V>, keys: Collection<String>): Map<String, V> {
        if (keys.isEmpty()) {
            return emptyMap()
        }
        val ordered = keys.toList()
        val found = commands.mget(*ordered.map { valueKey(spec, it) }.toTypedArray()).await()
        return ordered.zip(found)
            .filter { (_, value) -> value.hasValue() }
            .associate { (key, value) -> key to codecOf(spec).decode(value.value) }
    }

    override suspend fun findMembers(index: String, after: String?, limit: Int): List<String> {
        val from = after?.let { Range.Boundary.excluding(it.toByteArray()) } ?: Range.Boundary.unbounded()
        val range = ZRange.byLex(Range.from(from, Range.Boundary.unbounded<ByteArray>())).limit(Limit.create(0, limit.toLong()))
        return commands.zrange(indexKey(index), range).await().map { String(it) }
    }

    /**
     * Deletes every key under the prefix, such as when the topics it copied have been deleted. It
     * isn't one step, so nothing else may use the store meanwhile.
     */
    suspend fun clear() {
        var cursor: KeyScanCursor<String> = commands.scan(ScanArgs.Builder.matches("$prefix*").limit(CLEAR_BATCH)).await()
        while (true) {
            if (cursor.keys.isNotEmpty()) {
                val _ = commands.del(*cursor.keys.toTypedArray()).await()
            }
            if (cursor.isFinished) {
                break
            }
            cursor = commands.scan(cursor, ScanArgs.Builder.matches("$prefix*").limit(CLEAR_BATCH)).await()
        }
    }

    override suspend fun findPositions(log: String): Map<String, String> =
        commands.hgetall(positionsKey(log)).await().mapValues { (_, position) -> String(position) }

    override suspend fun claim(log: String, stream: String): Long = commands.incr(epochKey(log, stream)).await()

    override suspend fun findEpoch(log: String, stream: String): Long =
        commands.get(epochKey(log, stream)).await()?.let { String(it).toLong() } ?: 0L

    override suspend fun write(changes: StoreChanges) {
        val fences = changes.changes.filterIsInstance<StoreChanges.Change.Fence>()
        // Before the transaction begins, so a value that can't be encoded fails with nothing to undo
        val values = changes.changes.map { change -> (change as? StoreChanges.Change.Put<*>)?.let { encoded(it) } }
        val writer = freeWriters.receive()
        try {
            // A caller that's cancelled, such as a save that stopped waiting, waits for it to end
            withContext(NonCancellable) {
                while (!tryToWrite(writer, changes, values, fences)) {
                    continue
                }
            }
        } finally {
            // There's room for every connection, so giving one back never waits
            val _ = freeWriters.trySend(writer)
        }
    }

    /**
     * Makes [changes] on [writer], each Put with its value in [values], unless a stream in [fences]
     * has been claimed with a later epoch, and says whether they were made. False means a claim landed
     * while they were being written, so the fences have to be checked again.
     */
    private suspend fun tryToWrite(
        writer: StatefulRedisConnection<String, ByteArray>,
        changes: StoreChanges,
        values: List<ByteArray?>,
        fences: List<StoreChanges.Change.Fence>
    ): Boolean {
        val transaction = writer.async()
        var began = false
        val result = try {
            if (fences.isNotEmpty()) {
                checkFences(transaction, fences)
            }
            // Sent with the changes and EXEC, and answered with them, so a write waits for Redis once
            val multi = transaction.multi()
            began = true
            changes.changes.zip(values).forEach { (change, value) ->
                val _ = when (change) {
                    is StoreChanges.Change.Put<*> -> transaction.set(valueKey(change.spec, change.key), checkNotNull(value))
                    is StoreChanges.Change.Delete -> transaction.del(valueKey(change.spec, change.key))
                    is StoreChanges.Change.Index -> transaction.zadd(indexKey(change.index), 0.0, change.member.toByteArray())
                    is StoreChanges.Change.Unindex -> transaction.zrem(indexKey(change.index), change.member.toByteArray())
                    is StoreChanges.Change.Position ->
                        transaction.hset(positionsKey(change.log), change.stream, change.position.toByteArray())
                    // Checked before the transaction began
                    is StoreChanges.Change.Fence -> null
                }
            }
            transaction.exec().await().also { val _ = multi.await() }
        } catch (e: Exception) {
            abandon(transaction, began, e)
            throw e
        }
        if (result.wasDiscarded() && fences.isEmpty()) {
            throw IllegalStateException("Redis discarded a write of ${changes.changes.size} changes")
        }
        return !result.wasDiscarded()
    }

    /**
     * Watches each of [fences]' epochs, so a claim that lands from now on discards the transaction,
     * and checks that none has been claimed since its write's epoch already
     */
    private suspend fun checkFences(
        transaction: RedisAsyncCommands<String, ByteArray>,
        fences: List<StoreChanges.Change.Fence>
    ) {
        val keys = fences.map { epochKey(it.log, it.stream) }
        // Sent together, since Redis answers a connection's commands in order
        val watched = transaction.watch(*keys.toTypedArray())
        val latest = transaction.mget(*keys.toTypedArray()).await()
        val _ = watched.await()
        fences.zip(latest).forEach { (fence, epoch) ->
            val claimed = epoch.getValueOrElse(null)?.let { String(it).toLong() } ?: 0L
            if (claimed > fence.epoch) {
                throw IllegalStateException("${fence.log} ${fence.stream} was claimed with epoch $claimed, after this write's ${fence.epoch}")
            }
        }
    }

    /**
     * Ends a transaction that stopped part way with [failure], so the connection is ready for the
     * next: DISCARD ends one that [began], and forgets what it watched, and UNWATCH forgets what
     * one that hadn't begun watched. If that fails too, it's kept with [failure].
     */
    private suspend fun abandon(transaction: RedisAsyncCommands<String, ByteArray>, began: Boolean, failure: Exception) {
        try {
            val _ = if (began) transaction.discard().await() else transaction.unwatch().await()
        } catch (e: Exception) {
            failure.addSuppressed(e)
        }
    }

    private fun <V : Any> encoded(change: StoreChanges.Change.Put<V>): ByteArray = codecOf(change.spec).encode(change.value)

    @Suppress("UNCHECKED_CAST")
    private fun <V : Any> codecOf(spec: ValueSpec<V>): StoreCodec<V> =
        codecs[spec.name] as StoreCodec<V>? ?: throw IllegalArgumentException("No codec for ${spec.name}")

    private fun valueKey(spec: ValueSpec<*>, key: String) = "${prefix}value:${spec.name}:$key"

    private fun indexKey(index: String) = "${prefix}index:$index"

    private fun positionsKey(log: String) = "${prefix}positions:$log"

    private fun epochKey(log: String, stream: String) = "${prefix}epoch:$log:$stream"

    override fun close() {
        writerConnections.forEach { it.close() }
        connection.close()
        client.shutdown()
    }

    private companion object {
        const val CLEAR_BATCH = 500L

        // About one for each repository, so their projections seldom wait for each other
        const val WRITERS = 8
    }
}

