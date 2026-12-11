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
import io.dfox.commerce.infrastructure.messaging.PartitionOffset
import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.dfox.commerce.infrastructure.messaging.TopicSpec
import io.dfox.commerce.service.PartitionProgress
import io.dfox.commerce.service.now
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.Tags
import io.micrometer.core.instrument.binder.kafka.KafkaClientMetrics
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener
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
import java.util.concurrent.ConcurrentHashMap

/**
 * The header naming a record's type, such as "io.dfox.commerce.avro.sales.SaleRecorded", which
 * says which generated class to read its bytes as
 */
internal const val TYPE_HEADER = "commerce.type"

/** The header naming the [CorrelationId] a record was written for */
internal const val CORRELATION_ID_HEADER = "commerce.correlation-id"

/** The header naming the [io.dfox.commerce.service.Actor] who started the work a record was written for */
internal const val ACTOR_HEADER = "commerce.actor"

/** The header naming the [io.dfox.commerce.infrastructure.messaging.Via] a record was written through */
internal const val VIA_HEADER = "commerce.via"

/**
 * A topic on Kafka, with each event written as Avro. The topic must already exist.
 *
 * Kafka has no retries of its own, so each consumer keeps them: a record that fails is tried again
 * after a delay that doubles each time, up to a limit, and after enough attempts the group moves
 * past it, leaving it in the topic, which keeps every record, for a replay to read. Attempts are
 * only counted in memory, so a restart starts them again.
 *
 * @param spec the topic's name and key
 * @param mapping how its events are written as Avro
 * @param connection the broker
 * @param retryDelay how long a record that failed waits to be tried again the first time
 * @param maxRetryDelay the longest it waits
 * @param maxAttempts how many times it's tried before the group moves past it
 * @param clock the time, which retries are due at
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

    /** The topic's own name, without the prefix */
    override val name: String = spec.name

    private val topic = connection.topicName(spec.name)

    // A repository reads its topic after every save, and making a consumer and finding the
    // topic's partitions each time takes far longer than the read, so one is kept for reading. A
    // read that finds it in use makes its own, so a read inside another can't wait on itself.
    private val reading = Mutex()

    private val partitions by lazy { connection.partitionsOf(topic) }

    private val keptReader = lazy { connection.reader().apply { assign(partitions) } }

    // Where the followers that clients share run, until the log closes
    private val following = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // One follower for each number of recent records asked for, which every client asking for it shares
    private val followers = ConcurrentHashMap<Int, Flow<LogRecord<E>>>()

    // Each group's consumer, which this node is one member of, and which it closes as it closes
    private val consumers = ConcurrentHashMap<String, Consumer>()

    /**
     * Sends the event to the partition its key goes to, with its type, and the work it was written
     * for, in its headers
     */
    @IgnorableReturnValue
    override suspend fun publish(event: E): LogPosition {
        val sent = connection.send(recordOf(event, workHeaders(currentCoroutineContext())))
        return PartitionOffset(sent.partition(), sent.offset())
    }

    /** Reads a [PartitionOffset] */
    override fun positionOf(encoded: String): LogPosition = PartitionOffset.parse(encoded)

    /** Finds the partition the event's key goes to, as a stream */
    override fun streamOf(event: E): String = streamOfKey(spec.key(event))

    /** Finds the partition the key goes to, by the same hash as Kafka's, as a stream */
    override fun streamOfKey(key: String): String = PartitionOffset.streamOf(partitionOf(key))

    /** Lists the topic's partitions, as streams */
    override fun streams(): List<String> = partitions.map { PartitionOffset.streamOf(it.partition()) }

    /**
     * The partition that [key] belongs in, by the same hash as Kafka's default partitioner. Each
     * record is given its partition rather than leaving it to the producer, so where a record goes
     * and which node owns it can't disagree.
     */
    private fun partitionOf(key: String): Int = Utils.toPositive(Utils.murmur2(key.toByteArray())) % partitions.size

    /** [event] as a record for this topic, written as Avro, with [work]'s headers */
    private fun recordOf(event: E, work: List<Pair<String, String>>): ProducerRecord<String, ByteArray> {
        val headers = RecordHeaders()
        val record = mapping.toAvro(event)
        val _ = headers.add(TYPE_HEADER, AvroCodec.typeOf(record).toByteArray())
        work.forEach { (name, value) -> val _ = headers.add(name, value.toByteArray()) }
        val value = AvroCodec.encode(record)
        val key = spec.key(event)
        return ProducerRecord(topic, partitionOf(key), key, value, headers)
    }

    /**
     * Reads the record with a consumer of its own, since a replay is rare, and the kept reader may
     * be part way through a read.
     */
    override suspend fun read(position: LogPosition): LogRecord<E>? =
        withContext(Dispatchers.IO) {
            val (partition, offset) = partitionOffsetOf(position)
            connection.reader().use { consumer ->
                consumer.assign(listOf(partition))
                val start = consumer.beginningOffsets(listOf(partition)).getValue(partition)
                val end = consumer.endOffsets(listOf(partition)).getValue(partition)
                if (offset !in start..<end) {
                    null
                }
                else {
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
        }

    /**
     * This node's one member of [group], which every caller asking for it shares, since a member
     * that stopped polling would hold up the group's rebalances until Kafka gave up on it
     */
    override fun consumer(group: String): EventConsumer<E> = consumers.computeIfAbsent(group) { Consumer(group) }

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
                    .forEach { record -> emit(read(record)) }
            }
        }
    }

    /**
     * Stops the followers, and closes every group's consumer and the consumer kept for reading, if
     * one was made, once nothing is reading. A consumer left open keeps its connection and its
     * metrics, so a process that makes many logs, as the tests do, would run out of memory.
     */
    fun close() {
        following.cancel()
        consumers.values.forEach { it.close() }
        if (keptReader.isInitialized()) {
            closeReader(keptReader.value)
        }
    }

    /**
     * Closes [reader] once the read using it has finished, since a consumer can't be used on two
     * threads at once. A read that's still going after [CLOSE_WAIT], such as one whose collector
     * stopped taking records, is woken, which ends its next poll, and the reader closed anyway.
     */
    private fun closeReader(reader: KafkaConsumer<String, ByteArray>) {
        val locked = runBlocking { withTimeoutOrNull(CLOSE_WAIT) { reading.lock() } } != null
        if (!locked) {
            reader.wakeup()
        }
        try {
            reader.close()
        } catch (_: ConcurrentModificationException) {
            // The read was using it at that moment, and it goes with the process that's stopping
        } finally {
            if (locked) {
                reading.unlock()
            }
        }
    }

    /**
     * Every client following with the same [recent] shares one consumer and its thread, which runs
     * while any of them is collecting, so a live view costs the broker nothing more per client. A
     * client that joins later starts with the latest [recent] records for each partition, from any
     * partition, rather than exactly [recent] from each. One too slow to keep up misses the records
     * it fell behind on, rather than holding up the others. If the consumer fails, it starts again a
     * moment later from the most recent records, which a client may already have.
     */
    override fun follow(recent: Int): Flow<LogRecord<E>> =
        followers.computeIfAbsent(recent) {
            followOnce(recent)
                .retryWhen { _, _ ->
                    delay(FOLLOW_RETRY)
                    true
                }
                .buffer(FOLLOW_BUFFER, BufferOverflow.DROP_OLDEST)
                .shareIn(
                    following,
                    // Forgets what it holds once nobody follows, since it starts again from the most recent
                    SharingStarted.WhileSubscribed(stopTimeoutMillis = 0, replayExpirationMillis = 0),
                    replay = recent * connection.partitionCount
                )
        }

    /**
     * Reads the topic from [recent] records before each partition's end, and then each new record, until
     * its collector goes. A consumer may be used by one thread at a time, which a dispatcher limited to
     * one gives it.
     */
    private fun followOnce(recent: Int): Flow<LogRecord<E>> =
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
                    consumer.poll(FOLLOW_POLL.toJavaDuration()).forEach { record -> emit(read(record)) }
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
     * [record] as a record of events. Its bytes come from outside the process, so
     * anything that goes wrong reading them, from bytes that aren't Avro to a schema this reader
     * doesn't have, is a failure to decode, which the consumer retries and then sets aside as a
     * dead letter.
     */
    private fun read(record: ConsumerRecord<String, ByteArray>): LogRecord<E> =
        LogRecord(
            log = name,
            position = PartitionOffset(record.partition(), record.offset()),
            key = record.key(),
            event = decode(record),
            correlationId = correlationIdIn(record.headers()),
            actor = actorIn(record.headers()),
            via = viaIn(record.headers()),
            writtenAt = record.timestamp().takeIf { it != ConsumerRecord.NO_TIMESTAMP }?.let(Instant::fromEpochMilliseconds)
        )

    /** The event in [record], or why it can't be read */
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
        val type = typeIn(record.headers())
            ?: return Err(EventDecodeFailed("Can't be read: no $TYPE_HEADER header"))
        return AvroCodec.decode(type, value)
    }

    /**
     * One group's place in the topic, on one node. It joins the group, which shares the topic's
     * partitions out between its members on every node, and the group's rebalances run inside its
     * polls. A partition it's given is read from where the group got to, and one it loses is
     * forgotten, since every acknowledgement is committed as it's made, so whichever member has it
     * next carries on from there. Its state is only touched on its own dispatcher, one call at a
     * time, as Kafka's consumer requires.
     *
     * On Kafka, the group is named after the topic as well, since a group whose consumers read
     * different topics, as the logger's do, rebalances them all whenever any one joins or leaves.
     */
    private inner class Consumer(override val group: String) : EventConsumer<E> {

        private val dispatcher = Dispatchers.IO.limitedParallelism(1)

        private val consumer: KafkaConsumer<String, ByteArray> = connection.consumer("$group.$name")

        // Kafka's own, such as how long its fetches take and how often the group rebalances
        private val metrics = KafkaClientMetrics(consumer, Tags.of(CLIENT_TAG, group)).also { it.bindTo(connection.meters) }

        // How many records are left in each partition it has, as of its last poll, for [BACKLOG]'s
        // gauges, which are read on another thread. Kafka's own lag only counts what it hasn't
        // fetched yet, and a poll fetches more than it delivers, so it would leave out the records
        // fetched but not yet handled.
        private val backlog = ConcurrentHashMap<TopicPartition, Long>()

        private val backlogGauges = mutableMapOf<TopicPartition, Gauge>()

        private val partitions = connection.partitionsOf(topic)

        // The next offset to deliver in each partition it's given, which is one past the last acknowledged
        private val next = mutableMapOf<TopicPartition, Long>()

        // Offsets the last poll received nothing at in each partition, before a record it
        // delivered, which an acknowledgement may skip over
        private val gaps = mutableMapOf<TopicPartition, Set<Long>>()

        private val attempts = mutableMapOf<TopicPartition, Int>()

        private val retryAt = mutableMapOf<TopicPartition, Instant>()

        private var lastError: String? = null

        // The partitions the group has given it, which only change inside a poll
        private var assigned = emptySet<TopicPartition>()

        private val rebalances = object : ConsumerRebalanceListener {
            override fun onPartitionsAssigned(added: Collection<TopicPartition>) {
                if (added.isEmpty()) {
                    return
                }
                val committed = consumer.committed(added.toSet())
                val starts = consumer.beginningOffsets(added)
                added.forEach { partition ->
                    next[partition] = committed[partition]?.offset() ?: starts.getValue(partition)
                    consumer.seek(partition, next.getValue(partition))
                }
                assigned = assigned + added
                added.forEach { partition ->
                    backlogGauges[partition] = Gauge.builder(BACKLOG, backlog) { it[partition]?.toDouble() ?: 0.0 }
                        // A group can read several topics, as the logger does, and their partitions share numbers
                        .tags(Tags.of(CLIENT_TAG, group, "topic", name, "partition", partition.partition().toString()))
                        .register(connection.meters)
                }
            }

            override fun onPartitionsRevoked(removed: Collection<TopicPartition>) {
                removed.forEach { partition ->
                    val _ = next.remove(partition)
                    val _ = gaps.remove(partition)
                    val _ = attempts.remove(partition)
                    val _ = retryAt.remove(partition)
                    val _ = backlog.remove(partition)
                    backlogGauges.remove(partition)?.let { gauge -> val _ = connection.meters.remove(gauge) }
                }
                assigned = assigned - removed.toSet()
            }

            // Another member may have them already, so they're let go of as if revoked
            override fun onPartitionsLost(lost: Collection<TopicPartition>) = onPartitionsRevoked(lost)
        }

        init {
            consumer.subscribe(listOf(topic), rebalances)
        }

        /**
         * Closes the consumer once any call it's in has finished, which leaves the group. One that
         * hasn't been closed after [CLOSE_WAIT], such as one in a long poll, is woken, which ends
         * the poll, and closed anyway, so stopping a node can't wait for good.
         */
        fun close() {
            metrics.close()
            // Started apart from the wait, since a block that's waiting for its thread can't be cancelled
            // until it gets it, which would hold the wait as long as the poll
            val closing = CoroutineScope(dispatcher).async {
                backlogGauges.values.forEach { gauge -> val _ = connection.meters.remove(gauge) }
                consumer.close()
            }
            val closed = runBlocking { withTimeoutOrNull(CLOSE_WAIT) { closing.await() } } != null
            if (!closed) {
                backlogGauges.values.toList().forEach { gauge -> val _ = connection.meters.remove(gauge) }
                consumer.wakeup()
                try {
                    consumer.close()
                } catch (_: ConcurrentModificationException) {
                    // The poll was using it at that moment, and it goes with the process that's stopping
                }
            }
        }

        /**
         * A record that wasn't acknowledged is read again, by seeking back to the group's place
         * before polling, since Kafka's consumer has already moved past it. A consumer that hasn't
         * been given any partitions yet waits a moment, however briefly it was asked to, since it
         * joins the group as it polls.
         */
        override suspend fun poll(max: Int, wait: Duration): List<List<LogRecord<E>>> =
            withContext(dispatcher) {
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
                val asked = untilRetry?.let { minOf(wait, it) } ?: wait
                val timeout = if (assigned.isEmpty()) maxOf(asked, JOIN_WAIT) else asked
                val records = consumer.poll(timeout.coerceAtLeast(Duration.ZERO).toJavaDuration())
                // A rebalance in the poll may have given it partitions, or taken them
                assigned.filter { it !in waiting }.mapNotNull { partition ->
                    val received = records.records(partition)
                    // Retention dropped what the group hadn't reached, so it carries on from the oldest left
                    received.firstOrNull()?.offset()?.let { first ->
                        if (first > next.getValue(partition)) {
                            next[partition] = first
                        }
                    }
                    val delivered = received.filter { it.offset() >= next.getValue(partition) }.take(max).map(::read)
                    // A transaction's commit marker, such as Kafka Streams writes, takes an offset
                    // but is never delivered, so the group moves past those too
                    if (delivered.isEmpty() && consumer.position(partition) > next.getValue(partition)) {
                        skipTo(partition, consumer.position(partition))
                    }
                    delivered.lastOrNull()?.let { last ->
                        val offsets = received.map { it.offset() }.toSet()
                        gaps[partition] = (next.getValue(partition) until positionOf(last).second).filterNot { it in offsets }.toSet()
                    }
                    delivered.takeIf { it.isNotEmpty() }
                }.also { recordBacklog() }
            }

        /**
         * How far behind each partition it has is, without asking the broker: what it hasn't fetched,
         * as the last fetch said, and what it has fetched but not delivered or had acknowledged
         */
        private fun recordBacklog() =
            assigned.forEach { partition ->
                val unfetched = consumer.currentLag(partition)
                if (unfetched.isPresent) {
                    backlog[partition] = unfetched.asLong + consumer.position(partition) - next.getValue(partition)
                }
            }

        // A partition the group took away since it was polled is another member's to finish, which reads it again
        override suspend fun acknowledge(record: LogRecord<E>) {
            withContext(dispatcher) {
                val (partition, offset) = positionOf(record)
                if (partition in assigned) {
                    // A transaction's markers between the group's place and this record were never delivered
                    val skipped = gaps[partition].orEmpty()
                    if (offset < next.getValue(partition) || (next.getValue(partition) until offset).any { it !in skipped }) {
                        throw IllegalStateException("$group acknowledged ${record.position} out of order")
                    }
                    moveFrom(partition, offset)
                }
            }
        }

        override suspend fun retryLater(record: LogRecord<E>, reason: String): EventDeadLettered? =
            withContext(dispatcher) {
                val (partition, offset) = positionOf(record)
                if (partition !in assigned) {
                    null
                }
                else {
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
            }

        override suspend fun progress(): ConsumerProgress =
            withContext(dispatcher) {
                val ends = consumer.endOffsets(partitions)
                // Other members handle the rest, so how far they've got is what the group committed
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

        /** The partition and offset of [record], which must be one of this topic's */
        private fun positionOf(record: LogRecord<E>): Pair<TopicPartition, Long> {
            val position = record.position as? PartitionOffset
                ?: throw IllegalStateException("${record.position} isn't a position in $name")
            return TopicPartition(topic, position.partition) to position.offset
        }
    }

    private companion object {
        /** How many records a consumer group has left in one partition, which is a subscription's backlog */
        const val BACKLOG = "commerce.consumer.backlog"

        val READ_POLL = 100.milliseconds
        val FOLLOW_POLL = 500.milliseconds
        val FOLLOW_RETRY = 1.seconds

        // Records a client can fall behind by before it misses some
        const val FOLLOW_BUFFER = 1000

        /** How long reading one record waits for the broker, which is a moment on a healthy one */
        val READ_WAIT = 10.seconds

        /** How long a poll waits, at least, while its consumer joins its group */
        val JOIN_WAIT = 200.milliseconds

        /** How long closing waits for a read to finish with the reader it shares, or a group's consumer for its poll */
        val CLOSE_WAIT = 5.seconds
    }
}
