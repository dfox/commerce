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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * A record's partition, and its offset in that partition, as Kafka has, with the [epoch] in force
 * there, which a reader starting after it begins from. See [StreamEpoch].
 */
data class PartitionOffset(val partition: Int, val offset: Long, val epoch: Long = EventLog.UNFENCED) : LogPosition {
    override val stream: String
        get() = streamOf(partition)

    // Positions kept before epochs were written have none, which reads back as unfenced
    override fun encoded(): String = if (epoch == EventLog.UNFENCED) "$partition@$offset" else "$partition@$offset/$epoch"

    override fun reaches(other: LogPosition): Boolean =
        other is PartitionOffset && other.partition == partition && offset >= other.offset

    override fun toString() = "p$partition@$offset"

    companion object {
        private val ENCODED = Regex("(\\d+)@(\\d+)(?:/(\\d+))?")

        /** The stream that [partition] is, such as "p7" */
        fun streamOf(partition: Int): String = "p$partition"

        /**
         * The position that [encoded] names, as [encoded] wrote it
         *
         * @throws IllegalArgumentException if it isn't one, which indicates a bug
         */
        fun parse(encoded: String): PartitionOffset {
            val (partition, offset, epoch) = ENCODED.matchEntire(encoded)?.destructured
                ?: throw IllegalArgumentException("Not a partition and offset: $encoded")
            return PartitionOffset(partition.toInt(), offset.toLong(), epoch.toLongOrNull() ?: EventLog.UNFENCED)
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
 * further behind than that skips the rest, as Kafka's retention does. Claim markers are kept among
 * the records, and readers leave them out, with what they fence off, as [EventLog] says.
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
    override suspend fun publish(event: E, epoch: Long): LogPosition {
        val key = spec.key(event)
        return lock.withLock {
            val partition = partitionOf(key)
            val record = LogRecord(
                log = name,
                position = PartitionOffset(partition, partitions[partition].end, epoch),
                key,
                event = Ok(event)
            )
            partitions[partition].append(Entry(record, epoch))
            published.value += 1
            record.position
        }
    }

    override suspend fun claim(stream: String, epoch: Long) {
        val partition = streams().indexOf(stream).takeIf { it >= 0 }
            ?: throw IllegalArgumentException("$name has no stream $stream")
        lock.withLock {
            partitions[partition].append(Entry(record = null, epoch))
            published.value += 1
        }
    }

    override fun streamOf(event: E): String = streamOfKey(spec.key(event))

    override fun streamOfKey(key: String): String = PartitionOffset.streamOf(partitionOf(key))

    override fun streams(): List<String> = (0 until partitionCount).map(PartitionOffset::streamOf)

    // mod rather than absoluteValue, which leaves Int.MIN_VALUE negative
    private fun partitionOf(key: String): Int = key.hashCode().mod(partitionCount)

    override fun positionOf(encoded: String): LogPosition = PartitionOffset.parse(encoded)

    override suspend fun read(position: LogPosition): LogRecord<E>? {
        val (partition, offset) = position as? PartitionOffset
            ?: throw IllegalArgumentException("$position isn't a position in $name")
        return lock.withLock {
            partitions.getOrNull(partition)?.takeIf { offset >= it.start }?.from(offset, 1)?.singleOrNull()?.record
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
            val start = starts[partition]
            var next = start?.let { it.offset + 1 } ?: 0L
            val epoch = StreamEpoch(start?.epoch ?: EventLog.UNFENCED)
            do {
                val batch = lock.withLock {
                    // Retention may have dropped records it hadn't reached yet
                    next = next.coerceAtLeast(records.start)
                    records.from(next, (ends[partition] - next).coerceIn(0, READ_BATCH.toLong()).toInt())
                }
                next += batch.size
                batch.forEach { entry -> entry.admittedBy(epoch)?.let { emit(it) } }
            } while (batch.isNotEmpty())
        }
    }

    override fun follow(recent: Int): Flow<LogRecord<E>> = flow {
        val next = lock.withLock { partitions.map { (it.end - recent).coerceAtLeast(it.start) }.toLongArray() }
        val epochs = partitions.map { StreamEpoch(EventLog.UNFENCED) }
        while (true) {
            val seen = published.value
            val records = lock.withLock {
                partitions.flatMapIndexed { partition, records ->
                    val read = records.from(next[partition], Int.MAX_VALUE)
                    next[partition] = records.end
                    read.mapNotNull { entry -> entry.admittedBy(epochs[partition]) }
                }
            }
            records.forEach { emit(it) }
            val _ = published.first { it > seen }
        }
    }

    /** Each partition's position in [after], whose next record a read starts from */
    private fun startsAfter(after: Collection<LogPosition>): Map<Int, PartitionOffset> =
        after.associate { position ->
            val start = position as? PartitionOffset
                ?: throw IllegalArgumentException("$position isn't a position in $name")
            start.partition to start
        }

    /** A record written with [epoch], or a claim marker carrying it if [record] is null */
    private class Entry<E : Any>(val record: LogRecord<E>?, val epoch: Long) {
        /** The record, if a reader that has got to [epoch]s delivers it, which a claim marker it takes in never is */
        fun admittedBy(epochs: StreamEpoch): LogRecord<E>? {
            if (record == null) {
                epochs.claim(epoch)
                return null
            }
            return record.takeIf { epochs.admits(epoch) }
        }
    }

    /** One partition's records, from offset [start], which is above 0 once retention has dropped some */
    private inner class Partition {
        val records = ArrayDeque<Entry<E>>()
        var start = 0L

        val end: Long
            get() = start + records.size

        fun append(entry: Entry<E>) {
            records.addLast(entry)
            if (retention != null && records.size > retention) {
                val _ = records.removeFirst()
                start += 1
            }
        }

        /** Up to [max] records from [offset], or from the oldest one kept if that's gone */
        fun from(offset: Long, max: Int): List<Entry<E>> {
            val first = (offset - start).coerceIn(0, records.size.toLong()).toInt()
            val last = (first.toLong() + max).coerceAtMost(records.size.toLong()).toInt()
            return records.subList(first, last).toList()
        }
    }

    /**
     * Where a group has got in each partition, with the epoch in force there, and what's waiting
     * to be tried again
     */
    private inner class Group {
        val committed = LongArray(partitionCount)
        val epochs = LongArray(partitionCount)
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
                    .map { partition -> deliverable(state, partition, max) }
                    .filter { it.isNotEmpty() }
            }

        /**
         * Up to [max] records the group hasn't finished in [partition], leaving out what a claim
         * fences off. Those before the first record it delivers are finished at once, so the
         * group's place moves past them.
         */
        private fun deliverable(state: Group, partition: Int, max: Int): List<LogRecord<E>> {
            val start = state.next(partition)
            val epochs = StreamEpoch(state.epochs[partition])
            val delivered = mutableListOf<LogRecord<E>>()
            for ((index, entry) in partitions[partition].from(start, Int.MAX_VALUE).withIndex()) {
                if (delivered.size >= max) {
                    break
                }
                val record = entry.admittedBy(epochs)
                if (record != null) {
                    delivered.add(record)
                }
                else if (delivered.isEmpty()) {
                    state.committed[partition] = start + index + 1
                    state.epochs[partition] = epochs.epoch
                }
            }
            return delivered
        }

        /** Whether the group would deliver nothing in [partition] from its place up to [offset] */
        private fun nothingDeliverableBefore(state: Group, partition: Int, offset: Long): Boolean {
            val start = state.next(partition)
            if (offset < start) {
                return false
            }
            val epochs = StreamEpoch(state.epochs[partition])
            return partitions[partition].from(start, (offset - start).toInt()).none { it.admittedBy(epochs) != null }
        }

        // A stream that moved since it was polled is the new owner's to finish, which it reads again
        override suspend fun acknowledge(record: LogRecord<E>) {
            lock.withLock {
                val state = state()
                val position = positionOf(record)
                if (!owns(position.partition)) {
                    return@withLock
                }
                // Records fenced off between the group's place and this one were never delivered
                if (!nothingDeliverableBefore(state, position.partition, position.offset)) {
                    throw IllegalStateException("$group acknowledged $position out of order")
                }
                state.committed[position.partition] = position.offset + 1
                state.epochs[position.partition] = position.epoch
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
                    state.epochs[partition] = positionOf(record).epoch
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
