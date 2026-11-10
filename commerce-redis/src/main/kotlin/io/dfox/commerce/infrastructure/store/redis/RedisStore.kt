package io.dfox.commerce.infrastructure.store.redis

import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.infrastructure.store.ValueSpec
import io.lettuce.core.Limit
import io.lettuce.core.Range
import io.lettuce.core.RedisClient
import io.lettuce.core.ScriptOutputType
import io.lettuce.core.SetArgs
import io.lettuce.core.ZRange
import io.lettuce.core.api.StatefulRedisConnection
import io.lettuce.core.codec.ByteArrayCodec
import io.lettuce.core.codec.RedisCodec
import io.lettuce.core.codec.StringCodec
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A store on Redis. Each kind of value is written with its codec in [codecs], under a key of its
 * own, an index is a sorted set whose members all score 0, so Redis orders them by their bytes, a
 * claim is a key set only if it's absent, and each log's positions are a hash by stream.
 *
 * A write is one transaction, on a connection of its own, since a transaction holds its
 * connection until it's done, so writes take turns while reads go on.
 */
class RedisStore(
    config: RedisConfig,
    codecs: List<StoreCodec<*>>
) : Store, AutoCloseable {

    private val prefix = config.prefix

    private val codecs = codecs.associateBy { it.spec.name }

    private val client = RedisClient.create(config.url)

    // Keys are text, and everything else bytes, since values are written by their codecs
    private val codec = RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE)

    private val connection: StatefulRedisConnection<String, ByteArray> = client.connect(codec)

    private val writer: StatefulRedisConnection<String, ByteArray> = client.connect(codec)

    private val writing = Mutex()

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

    // Set only if absent, answering with what was there, in one step, so two can't both claim it
    override suspend fun claim(claims: String, key: String, holder: String): String? {
        val held = commands.setGet(claimKey(claims, key), holder.toByteArray(), SetArgs.Builder.nx()).await()?.let { String(it) }
        return if (held == null || held == holder) null else held
    }

    // Deleted only if [holder] still has it, in one step, so another holder's claim is left alone
    override suspend fun unclaim(claims: String, key: String, holder: String) {
        val _ = commands.eval<Long>(UNCLAIM, ScriptOutputType.INTEGER, arrayOf(claimKey(claims, key)), holder.toByteArray()).await()
    }

    override suspend fun findPositions(log: String): Map<String, String> =
        commands.hgetall(positionsKey(log)).await().mapValues { (_, position) -> String(position) }

    override suspend fun write(changes: StoreChanges) {
        writing.withLock {
            val transaction = writer.async()
            val _ = transaction.multi().await()
            changes.changes.forEach { change ->
                val _ = when (change) {
                    is StoreChanges.Change.Put<*> -> transaction.set(valueKey(change.spec, change.key), encoded(change))
                    is StoreChanges.Change.Delete -> transaction.del(valueKey(change.spec, change.key))
                    is StoreChanges.Change.Index -> transaction.zadd(indexKey(change.index), 0.0, change.member.toByteArray())
                    is StoreChanges.Change.Unindex -> transaction.zrem(indexKey(change.index), change.member.toByteArray())
                    is StoreChanges.Change.Position ->
                        transaction.hset(positionsKey(change.log), change.stream, change.position.toByteArray())
                }
            }
            val result = transaction.exec().await()
            if (result.wasDiscarded()) {
                throw IllegalStateException("Redis discarded a write of ${changes.changes.size} changes")
            }
        }
    }

    private fun <V : Any> encoded(change: StoreChanges.Change.Put<V>): ByteArray = codecOf(change.spec).encode(change.value)

    @Suppress("UNCHECKED_CAST")
    private fun <V : Any> codecOf(spec: ValueSpec<V>): StoreCodec<V> =
        codecs[spec.name] as StoreCodec<V>? ?: throw IllegalArgumentException("No codec for ${spec.name}")

    private fun valueKey(spec: ValueSpec<*>, key: String) = "${prefix}value:${spec.name}:$key"

    private fun indexKey(index: String) = "${prefix}index:$index"

    private fun claimKey(claims: String, key: String) = "${prefix}claim:$claims:$key"

    private fun positionsKey(log: String) = "${prefix}positions:$log"

    override fun close() {
        writer.close()
        connection.close()
        client.shutdown()
    }

    private companion object {
        val UNCLAIM = """
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
        """.trimIndent()
    }
}
