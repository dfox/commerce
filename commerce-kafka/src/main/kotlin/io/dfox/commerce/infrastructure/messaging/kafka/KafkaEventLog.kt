package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import io.dfox.commerce.infrastructure.avro.AvroCodec
import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.messaging.ConsumerProgress
import io.dfox.commerce.infrastructure.messaging.EventConsumer
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.EventDeadLettered
import io.dfox.commerce.infrastructure.messaging.LogPosition
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.messaging.owns
import io.dfox.commerce.infrastructure.messaging.PartitionOffset
import io.dfox.commerce.infrastructure.messaging.TopicSpec
import io.dfox.commerce.service.PartitionProgress
import io.dfox.commerce.service.now
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.consumer.OffsetAndMetadata
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.utils.Utils
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlin.time.toJavaDuration

/**
 * The header naming a record's type, such as "io.dfox.commerce.avro.sales.SaleRecorded", which
 * says which generated class to read its bytes as
 */
internal const val TYPE_HEADER = "commerce.type"

/**
 * [spec]'s topic on Kafka, with each event written as Avro by [mapping] and [AvroCodec]. The topic
 * must already exist.
 *
 * Kafka has no retries of its own, so each consumer keeps them, as the log in memory does: a
 * record that fails is tried again after [retryDelay], doubling up to [maxRetryDelay], and after
 * [maxAttempts] the group moves past it, leaving it in the topic, which keeps every record, for a
 * replay to read. Attempts are only counted in memory, so a restart starts them again.
 */
internal class KafkaEventLog<E : Any>(
    private val spec: TopicSpec<E>,
    private val mapping: AvroMapping<E>,
    private val connection: KafkaConnection,
    private val retryDelay: Duration = 200.milliseconds,
    private val maxRetryDelay: Duration = 30.seconds,
    private val maxAttempts: Int = 10,
    private val clock: () -> Instant = ::now
) : EventLog<E> {

    override val name: String = spec.name

    private val topic = connection.topicName(spec.name)

    // A repository reads its topic after every save, and making a consumer and finding the
    // topic's partitions each time takes far longer than the read, so one is kept for reading. A
    // read that finds it in use makes its own, so a read inside another can't wait on itself.
    private val reading = Mutex()

    private val partitions by lazy { connection.partitionsOf(topic) }

    private val keptReader = lazy { connection.reader().apply { assign(partitions) } }

    @IgnorableReturnValue
    override suspend fun publish(event: E): LogPosition {
        val sent = connection.send(recordOf(event))
        return PartitionOffset(sent.partition(), sent.offset())
    }

    override fun positionOf(encoded: String): LogPosition = PartitionOffset.parse(encoded)

    override fun streamOf(event: E): String = streamOfKey(spec.key(event))

    override fun streamOfKey(key: String): String = PartitionOffset.streamOf(partitionOf(key))

    override fun streams(): List<String> = partitions.map { PartitionOffset.streamOf(it.partition()) }

    /**
     * The partition that [key] belongs in, by the same hash as Kafka's default partitioner. Each
     * record is given its partition rather than leaving it to the producer, so where a record goes
     * and which node owns it can't disagree.
     */
    private fun partitionOf(key: String): Int = Utils.toPositive(Utils.murmur2(key.toByteArray())) % partitions.size

    /** [event] as a record for this topic, written as Avro */
    fun recordOf(event: E): ProducerRecord<String, ByteArray> {
        val headers = RecordHeaders()
        val record = mapping.toAvro(event)
        val _ = headers.add(TYPE_HEADER, AvroCodec.typeOf(record).toByteArray())
        val value = AvroCodec.encode(record)
        val key = spec.key(event)
        return ProducerRecord(topic, partitionOf(key), key, value, headers)
    }

    // Its own consumer, since a replay is rare, and the kept reader may be part way through a read
    override suspend fun read(position: LogPosition): LogRecord<E>? =
        withContext(Dispatchers.IO) {
            val (partition, offset) = partitionOffsetOf(position)
            connection.reader().use { consumer ->
                consumer.assign(listOf(partition))
                val start = consumer.beginningOffsets(listOf(partition)).getValue(partition)
                val end = consumer.endOffsets(listOf(partition)).getValue(partition)
                if (offset !in start..<end) {
                    return@use null
                }
                consumer.seek(partition, offset)
                // A transaction's marker or an aborted record is never returned, so the first
                // record that comes back may be past the one asked for
                val deadline = TimeSource.Monotonic.markNow() + READ_WAIT
                var records = consumer.poll(READ_POLL.toJavaDuration()).records(partition)
                while (records.isEmpty() && consumer.position(partition) <= offset) {
                    if (deadline.hasPassedNow()) {
                        throw IllegalStateException("$name didn't return $position within $READ_WAIT")
                    }
                    records = consumer.poll(READ_POLL.toJavaDuration()).records(partition)
                }
                records.firstOrNull()?.takeIf { it.offset() == offset }?.let(::read)
            }
        }

    override fun consumer(group: String, ownership: Ownership): EventConsumer<E> = Consumer(group, ownership)

    /**
     * Each poll is one batch, and the next isn't fetched until the collector has taken it. A poll
     * can bring back records past a partition's end, which are left out, and a partition that's
     * reached its end is paused so that it stops fetching while the others catch up.
     */
    override fun readAll(after: Collection<LogPosition>, streams: (String) -> Boolean): Flow<LogRecord<E>> =
        flow {
            val selected = partitions.filter { streams(PartitionOffset.streamOf(it.partition())) }
            if (reading.tryLock()) {
                try {
                    readAll(keptReader.value, after, selected)
                } finally {
                    reading.unlock()
                }
            }
            else {
                connection.reader().use { consumer ->
                    consumer.assign(partitions)
                    readAll(consumer, after, selected)
                }
            }
        }.flowOn(Dispatchers.IO.limitedParallelism(1))

    /**
     * Every record in [selected] after [after], read with [consumer], which is assigned every
     * partition, and has the rest paused
     */
    private suspend fun FlowCollector<LogRecord<E>>.readAll(
        consumer: KafkaConsumer<String, ByteArray>,
        after: Collection<LogPosition>,
        selected: List<TopicPartition>
    ) {
        if (selected.isEmpty()) {
            return
        }
        consumer.pause(partitions - selected.toSet())
        consumer.seekToBeginning(selected)
        // A partition with a position starts just after it, and the rest from the beginning
        after.forEach { position ->
            val (partition, offset) = partitionOffsetOf(position)
            if (partition in selected) {
                consumer.seek(partition, offset + 1)
            }
        }
        val ends = consumer.endOffsets(selected)
        consumer.resume(selected)
        while (selected.any { consumer.position(it) < ends.getValue(it) }) {
            consumer.pause(selected.filter { consumer.position(it) >= ends.getValue(it) })
            val records = consumer.poll(READ_POLL.toJavaDuration())
            selected.forEach { partition ->
                records.records(partition)
                    .filter { it.offset() < ends.getValue(partition) }
                    .forEach { emit(read(it)) }
            }
        }
    }

    /** Closes the consumer kept for reading, if one was made, once nothing is reading */
    fun close() {
        if (keptReader.isInitialized()) {
            keptReader.value.close()
        }
    }

    // A consumer may be used by one thread at a time, which a dispatcher limited to one gives it
    override fun follow(recent: Int): Flow<LogRecord<E>> =
        flow {
            connection.consumer(group = null).use { consumer ->
                val partitions = connection.partitionsOf(topic)
                consumer.assign(partitions)
                val starts = consumer.beginningOffsets(partitions)
                val ends = consumer.endOffsets(partitions)
                partitions.forEach { partition ->
                    consumer.seek(partition, maxOf(starts.getValue(partition), ends.getValue(partition) - recent))
                }
                // A poll blocks rather than suspends, so a quiet topic would otherwise never notice
                // that its collector has gone, and would keep its consumer and thread for good
                while (true) {
                    currentCoroutineContext().ensureActive()
                    consumer.poll(FOLLOW_POLL.toJavaDuration()).forEach { emit(read(it)) }
                }
            }
        }.flowOn(Dispatchers.IO.limitedParallelism(1))

    /** The partition and offset that [position] names in this topic */
    private fun partitionOffsetOf(position: LogPosition): Pair<TopicPartition, Long> {
        val (partition, offset) = position as? PartitionOffset
            ?: throw IllegalArgumentException("$position isn't a position in $name")
        return TopicPartition(topic, partition) to offset
    }

    /**
     * [record] as a record of events. Its bytes come from outside the process, so anything that goes
     * wrong reading them, from bytes that aren't Avro to a schema this reader doesn't have, is a
     * failure to decode, which the consumer retries and then sets aside as a dead letter.
     */
    private fun read(record: ConsumerRecord<String, ByteArray>): LogRecord<E> =
        LogRecord(
            log = name,
            position = PartitionOffset(record.partition(), record.offset()),
            key = record.key(),
            event = decode(record)
        )

    private fun decode(record: ConsumerRecord<String, ByteArray>): Result<E, EventDecodeFailed> =
        try {
            record.value()
                ?.let { value -> decodeValue(record, value).andThen(mapping::fromAvro) }
                ?: Err(EventDecodeFailed("Empty record"))
        } catch (e: Exception) {
            Err(EventDecodeFailed("Can't be read: $e"))
        }

    /** The record's bytes, as the type its header names */
    private fun decodeValue(record: ConsumerRecord<String, ByteArray>, value: ByteArray): Result<Any, EventDecodeFailed> {
        val type = record.headers().lastHeader(TYPE_HEADER)?.value()?.let { String(it) }
            ?: return Err(EventDecodeFailed("Can't be read: no $TYPE_HEADER header"))
        return AvroCodec.decode(type, value)
    }

    /**
     * One group's place in the topic, on one node. It's assigned the partitions that [ownership]
     * says its node owns, rather than joining the group, since nodes already share the partitions
     * out through the ownership group, and that keeps it from waiting on a rebalance of its own.
     * Each node commits only its own partitions' places. Its state is only touched on its own
     * dispatcher, one call at a time, as Kafka's consumer requires.
     */
    private inner class Consumer(override val group: String, private val ownership: Ownership) : EventConsumer<E> {

        private val dispatcher = Dispatchers.IO.limitedParallelism(1)

        private val consumer: KafkaConsumer<String, ByteArray> = connection.consumer(group)

        private val partitions = connection.partitionsOf(topic)

        // The next offset to deliver in each partition it's assigned, which is one past the last acknowledged
        private val next = mutableMapOf<TopicPartition, Long>()

        private val attempts = mutableMapOf<TopicPartition, Int>()

        private val retryAt = mutableMapOf<TopicPartition, Instant>()

        private var lastError: String? = null

        // The partitions it's assigned, which are those its node owned when it last looked
        private var assigned = emptySet<TopicPartition>()

        init {
            reassign()
        }

        /**
         * Assigns the consumer the partitions its node owns now. One it has just taken over starts
         * from where the group got to, and one it has lost is forgotten, since its new owner
         * carries on from what this one committed.
         */
        private fun reassign() {
            val owned = partitions.filter { ownership.owns(PartitionOffset.streamOf(it.partition())) }.toSet()
            if (owned == assigned) {
                return
            }
            consumer.assign(owned)
            val added = owned - assigned
            if (added.isNotEmpty()) {
                val committed = consumer.committed(added)
                val starts = consumer.beginningOffsets(added)
                added.forEach { partition ->
                    next[partition] = committed[partition]?.offset() ?: starts.getValue(partition)
                    consumer.seek(partition, next.getValue(partition))
                }
            }
            (assigned - owned).forEach { partition ->
                val _ = next.remove(partition)
                val _ = attempts.remove(partition)
                val _ = retryAt.remove(partition)
            }
            assigned = owned
        }

        /**
         * A record that wasn't acknowledged is read again, by seeking back to the group's place
         * before polling, since Kafka's consumer has already moved past it
         */
        override suspend fun poll(max: Int, wait: Duration): List<List<LogRecord<E>>> =
            withContext(dispatcher) {
                reassign()
                // A consumer with nothing assigned can't poll, so it only waits
                if (assigned.isEmpty()) {
                    delay(wait)
                    return@withContext emptyList()
                }
                val at = clock()
                val (due, waiting) = assigned.partition { partition -> retryAt[partition]?.let { at >= it } ?: true }
                consumer.pause(waiting)
                consumer.resume(due)
                due.forEach { partition ->
                    if (consumer.position(partition) != next.getValue(partition)) {
                        consumer.seek(partition, next.getValue(partition))
                    }
                }
                val untilRetry = waiting.mapNotNull { retryAt[it] }.minOrNull()?.let { it - at }
                val timeout = untilRetry?.let { minOf(wait, it) } ?: wait
                val records = consumer.poll(timeout.coerceAtLeast(Duration.ZERO).toJavaDuration())
                due.mapNotNull { partition ->
                    val received = records.records(partition).take(max)
                    // Retention dropped what the group hadn't reached, so it carries on from the oldest left
                    received.firstOrNull()?.offset()?.let { first ->
                        if (first > next.getValue(partition)) {
                            next[partition] = first
                        }
                    }
                    // A transaction's commit marker takes an offset but is never delivered, so when
                    // only markers are left, the group moves past them rather than stay one behind
                    if (received.isEmpty() && consumer.position(partition) > next.getValue(partition)) {
                        skipTo(partition, consumer.position(partition))
                    }
                    received.map { read(it) }.takeIf { it.isNotEmpty() }
                }
            }

        // A partition that moved since it was polled is the new owner's to finish, which it reads again
        override suspend fun acknowledge(record: LogRecord<E>) {
            withContext(dispatcher) {
                reassign()
                val (partition, offset) = positionOf(record)
                if (partition !in assigned) {
                    return@withContext
                }
                if (offset != next.getValue(partition)) {
                    throw IllegalStateException("$group acknowledged ${record.position} out of order")
                }
                moveFrom(partition, offset)
            }
        }

        override suspend fun retryLater(record: LogRecord<E>, reason: String): EventDeadLettered? =
            withContext(dispatcher) {
                reassign()
                val (partition, offset) = positionOf(record)
                if (partition !in assigned) {
                    return@withContext null
                }
                val tries = (attempts[partition] ?: 0) + 1
                lastError = reason
                if (tries >= maxAttempts) {
                    moveFrom(partition, offset)
                    EventDeadLettered(
                        createdAt = clock(),
                        group,
                        record,
                        attempts = tries,
                        lastError = reason
                    )
                }
                else {
                    attempts[partition] = tries
                    retryAt[partition] = clock() + backoff(tries)
                    null
                }
            }

        override suspend fun progress(): ConsumerProgress =
            withContext(dispatcher) {
                reassign()
                val ends = consumer.endOffsets(partitions)
                // Other nodes handle the rest, so how far they've got is what the group committed
                val others = (partitions - assigned).toSet()
                val committed = if (others.isEmpty()) emptyMap() else consumer.committed(others)
                val starts = consumer.beginningOffsets(others)
                val progress = partitions.sortedBy { it.partition() }.map { partition ->
                    val handled = next[partition] ?: committed[partition]?.offset() ?: starts.getValue(partition)
                    PartitionProgress(partition.partition(), handled, end = ends.getValue(partition))
                }
                ConsumerProgress(
                    backlog = progress.sumOf { it.end - it.handled },
                    lastError = lastError,
                    partitions = progress
                )
            }

        /** Commits past [offset] in [partition], so the group won't see it again */
        private fun moveFrom(partition: TopicPartition, offset: Long) = skipTo(partition, offset + 1)

        /** Commits [offset] as the group's place in [partition] */
        private fun skipTo(partition: TopicPartition, offset: Long) {
            consumer.commitSync(mapOf(partition to OffsetAndMetadata(offset)))
            next[partition] = offset
            val _ = attempts.remove(partition)
            val _ = retryAt.remove(partition)
            if (retryAt.isEmpty()) {
                lastError = null
            }
        }

        /** Twice as long after each failure of the same record, up to [maxRetryDelay] */
        private fun backoff(attempts: Int): Duration =
            (retryDelay * (1 shl (attempts - 1).coerceIn(0, 20))).coerceAtMost(maxRetryDelay)

        private fun positionOf(record: LogRecord<E>): Pair<TopicPartition, Long> {
            val position = record.position as? PartitionOffset
                ?: throw IllegalStateException("${record.position} isn't a position in $name")
            return TopicPartition(topic, position.partition) to position.offset
        }
    }

    private companion object {
        val READ_POLL = 100.milliseconds
        val FOLLOW_POLL = 500.milliseconds

        /** How long reading one record waits for the broker, which is a moment on a healthy one */
        val READ_WAIT = 10.seconds
    }
}
