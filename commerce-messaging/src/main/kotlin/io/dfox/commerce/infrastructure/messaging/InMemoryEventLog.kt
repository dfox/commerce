package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Ok
import io.dfox.commerce.service.PartitionProgress
import io.dfox.commerce.service.now
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.absoluteValue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A record's partition, and its offset in that partition, as Kafka has */
data class PartitionOffset(val partition: Int, val offset: Long) : LogPosition {
    override val stream: String
        get() = streamOf(partition)

    override fun encoded(): String = "$partition@$offset"

    override fun reaches(other: LogPosition): Boolean =
        other is PartitionOffset && other.partition == partition && offset >= other.offset

    override fun toString() = "p$partition@$offset"

    companion object {
        private val ENCODED = Regex("(\\d+)@(\\d+)")

        /** The stream that [partition] is, such as "p7" */
        fun streamOf(partition: Int): String = "p$partition"

        /**
         * The position that [encoded] names, as [encoded] wrote it
         *
         * @throws IllegalArgumentException if it isn't one, which indicates a bug
         */
        fun parse(encoded: String): PartitionOffset {
            val (partition, offset) = ENCODED.matchEntire(encoded)?.destructured
                ?: throw IllegalArgumentException("Not a partition and offset: $encoded")
            return PartitionOffset(partition.toInt(), offset.toLong())
        }
    }
}

/**
 * A log in memory that works as Kafka does, for [spec]'s topic. Records are split across
 * [partitionCount] partitions by key, so only records with the same key keep their order, and each
 * group has a committed offset per partition. Events are kept as they are, since nothing outside
 * the process reads them, so a record can always be read. A record that fails is tried again after [retryDelay], doubling up to
 * [maxRetryDelay], and becomes a dead letter after [maxAttempts], which rides out an outage of a minute or so.
 * With a [retention], each partition keeps only its newest records, and a group that falls
 * further behind than that skips the rest, as Kafka's retention does.
 */
class InMemoryEventLog<E : Any>(
    private val spec: TopicSpec<E>,
    private val partitionCount: Int = 2,
    private val retention: Int? = null,
    private val retryDelay: Duration = 200.milliseconds,
    private val maxRetryDelay: Duration = 30.seconds,
    private val maxAttempts: Int = 10,
    private val clock: () -> Instant = ::now
) : EventLog<E> {

    override val name: String = spec.name

    // Guards the partitions and every group's place in them
    private val lock = Mutex()

    private val partitions = List(partitionCount) { Partition() }

    private val groups = mutableMapOf<String, Group>()

    // How many records it has ever had, which only goes up, for readers waiting for the next one
    private val published = MutableStateFlow(0L)

    @IgnorableReturnValue
    override suspend fun publish(event: E): LogPosition {
        val key = spec.key(event)
        return lock.withLock {
            val partition = partitionOf(key)
            val record = partitions[partition].append(key, event, partition)
            published.value += 1
            record.position
        }
    }

    override fun streamOf(event: E): String = streamOfKey(spec.key(event))

    override fun streamOfKey(key: String): String = PartitionOffset.streamOf(partitionOf(key))

    override fun streams(): List<String> = (0 until partitionCount).map(PartitionOffset::streamOf)

    private fun partitionOf(key: String): Int = key.hashCode().absoluteValue % partitionCount

    override fun positionOf(encoded: String): LogPosition = PartitionOffset.parse(encoded)

    override suspend fun read(position: LogPosition): LogRecord<E>? {
        val (partition, offset) = position as? PartitionOffset
            ?: throw IllegalArgumentException("$position isn't a position in $name")
        return lock.withLock {
            partitions.getOrNull(partition)?.takeIf { offset >= it.start }?.from(offset, 1)?.singleOrNull()
        }
    }

    override fun consumer(group: String, ownership: Ownership): EventConsumer<E> = Consumer(group, ownership)

    // The lock is only held for each batch, so publishing carries on while a slow collector reads
    override fun readAll(after: Collection<LogPosition>, streams: (String) -> Boolean): Flow<LogRecord<E>> = flow {
        val starts = startsAfter(after)
        val ends = lock.withLock { partitions.map { it.end } }
        partitions.forEachIndexed { partition, records ->
            if (!streams(PartitionOffset.streamOf(partition))) {
                return@forEachIndexed
            }
            var next = starts[partition] ?: 0L
            do {
                val batch = lock.withLock {
                    // Retention may have dropped records it hadn't reached yet
                    next = next.coerceAtLeast(records.start)
                    records.from(next, (ends[partition] - next).coerceIn(0, READ_BATCH.toLong()).toInt())
                }
                next += batch.size
                batch.forEach { emit(it) }
            } while (batch.isNotEmpty())
        }
    }

    override fun follow(recent: Int): Flow<LogRecord<E>> = flow {
        val next = lock.withLock { partitions.map { (it.end - recent).coerceAtLeast(it.start) }.toLongArray() }
        while (true) {
            val seen = published.value
            val records = lock.withLock {
                partitions.flatMapIndexed { partition, records ->
                    val read = records.from(next[partition], Int.MAX_VALUE)
                    next[partition] = records.end
                    read
                }
            }
            records.forEach { emit(it) }
            val _ = published.first { it > seen }
        }
    }

    /** The offset to start each partition from, just after its position in [after], if it has one */
    private fun startsAfter(after: Collection<LogPosition>): Map<Int, Long> =
        after.associate { position ->
            val (partition, offset) = position as? PartitionOffset
                ?: throw IllegalArgumentException("$position isn't a position in $name")
            partition to offset + 1
        }

    /** One partition's records, from offset [start], which is above 0 once retention has dropped some */
    private inner class Partition {
        val records = ArrayDeque<LogRecord<E>>()
        var start = 0L

        val end: Long
            get() = start + records.size

        fun append(key: String, event: E, partition: Int): LogRecord<E> {
            val record = LogRecord(
                log = name,
                position = PartitionOffset(partition, end),
                key,
                event = Ok(event)
            )
            records.addLast(record)
            if (retention != null && records.size > retention) {
                val _ = records.removeFirst()
                start += 1
            }
            return record
        }

        /** Up to [max] records from [offset], or from the oldest one kept if that's gone */
        fun from(offset: Long, max: Int): List<LogRecord<E>> {
            val first = (offset - start).coerceIn(0, records.size.toLong()).toInt()
            val last = (first.toLong() + max).coerceAtMost(records.size.toLong()).toInt()
            return records.subList(first, last).toList()
        }
    }

    /** Where a group has got in each partition, and what's waiting to be tried again */
    private inner class Group {
        val committed = LongArray(partitionCount)
        val attempts = IntArray(partitionCount)
        val retryAt = arrayOfNulls<Instant>(partitionCount)
        var lastError: String? = null

        /** The next offset to read in [partition], past anything retention dropped */
        fun next(partition: Int): Long = committed[partition].coerceAtLeast(partitions[partition].start)
    }

    /** A group's place is kept by the log, so a node that takes a stream over carries on from it */
    private inner class Consumer(override val group: String, private val ownership: Ownership) : EventConsumer<E> {

        private fun owns(partition: Int) = ownership.owns(PartitionOffset.streamOf(partition))

        private fun state(): Group = groups.getOrPut(group) { Group() }

        override suspend fun poll(max: Int, wait: Duration): List<List<LogRecord<E>>> {
            // Read before looking, so that a record published in between still ends the wait
            val seen = published.value
            val ready = ready(max)
            if (ready.isNotEmpty() || wait <= Duration.ZERO) {
                return ready
            }
            val untilRetry = lock.withLock { state().retryAt.filterNotNull().minOrNull() }?.let { it - clock() }
            val _ = withTimeoutOrNull(minOf(wait, untilRetry ?: wait)) { published.first { it > seen } }
            return ready(max)
        }

        /** What's in each partition past the group's place, leaving out a partition waiting to retry */
        private suspend fun ready(max: Int): List<List<LogRecord<E>>> =
            lock.withLock {
                val state = state()
                val at = clock()
                partitions.indices
                    .filter { partition -> owns(partition) }
                    .filter { partition -> state.retryAt[partition]?.let { at >= it } ?: true }
                    .map { partition -> partitions[partition].from(state.next(partition), max) }
                    .filter { it.isNotEmpty() }
            }

        // A stream that moved since it was polled is the new owner's to finish, which it reads again
        override suspend fun acknowledge(record: LogRecord<E>) {
            lock.withLock {
                val state = state()
                val position = positionOf(record)
                if (!owns(position.partition)) {
                    return@withLock
                }
                if (position.offset != state.next(position.partition)) {
                    throw IllegalStateException("$group acknowledged $position out of order")
                }
                state.committed[position.partition] = position.offset + 1
                state.attempts[position.partition] = 0
                state.retryAt[position.partition] = null
                if (state.retryAt.all { it == null }) {
                    state.lastError = null
                }
            }
        }

        override suspend fun retryLater(record: LogRecord<E>, reason: String): EventDeadLettered? =
            lock.withLock {
                val state = state()
                val partition = positionOf(record).partition
                if (!owns(partition)) {
                    return@withLock null
                }
                val attempts = state.attempts[partition] + 1
                state.lastError = reason
                if (attempts >= maxAttempts) {
                    state.committed[partition] = positionOf(record).offset + 1
                    state.attempts[partition] = 0
                    state.retryAt[partition] = null
                    EventDeadLettered(
                        createdAt = clock(),
                        group,
                        record,
                        attempts,
                        lastError = reason
                    )
                }
                else {
                    state.attempts[partition] = attempts
                    state.retryAt[partition] = clock() + backoff(attempts)
                    null
                }
            }

        override suspend fun progress(): ConsumerProgress =
            lock.withLock {
                val state = state()
                val progress = partitions.indices.map { partition ->
                    PartitionProgress(partition, handled = state.next(partition), end = partitions[partition].end)
                }
                ConsumerProgress(
                    backlog = progress.sumOf { it.end - it.handled },
                    lastError = state.lastError,
                    partitions = progress
                )
            }

        /** Twice as long after each failure of the same record, up to [maxRetryDelay] */
        private fun backoff(attempts: Int): Duration =
            (retryDelay * (1 shl (attempts - 1).coerceIn(0, 20))).coerceAtMost(maxRetryDelay)

        private fun positionOf(record: LogRecord<E>): PartitionOffset =
            record.position as? PartitionOffset
                ?: throw IllegalStateException("${record.position} isn't a position in $name")
    }

    internal companion object {
        /** How many records [readAll] takes from a partition under the lock at once */
        const val READ_BATCH = 500
    }
}
