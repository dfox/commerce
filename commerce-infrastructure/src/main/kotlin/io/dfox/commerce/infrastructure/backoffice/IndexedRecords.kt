package io.dfox.commerce.infrastructure.backoffice

import com.github.michaelbull.result.Err
import io.dfox.commerce.domain.Page
import io.dfox.commerce.infrastructure.keepRunning
import io.dfox.commerce.infrastructure.messaging.EventConsumer
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.JsonMessages
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.SoleSweeper
import io.dfox.commerce.infrastructure.messaging.Sweeper
import io.dfox.commerce.infrastructure.search.RecordDocument
import io.dfox.commerce.infrastructure.search.RecordIndex
import io.dfox.commerce.infrastructure.search.RecordPage
import io.dfox.commerce.infrastructure.search.RecordPlace
import io.dfox.commerce.service.Actor
import io.dfox.commerce.service.ServiceFailure
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.backoffice.RecordCursor
import io.dfox.commerce.service.backoffice.RecordView
import io.dfox.commerce.service.backoffice.Records
import io.dfox.commerce.service.now
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Writing a batch of a log's records to the index failed, which is an outage or a bug, and the
 * batch is tried again.
 *
 * @property createdAt when it failed
 * @property log the log whose records it was writing, or "build" for building the index from every
 * log
 * @property cause what went wrong
 */
data class RecordIndexingFailed(
    override val createdAt: Instant,
    val log: String,
    override val cause: Exception
) : ServiceFailure

/**
 * Every record from [logs], found by the work it was written for, which it keeps in [index]. It
 * reads each log as the consumer group "records", as the logger does, so every node shares the
 * work, and writes each record as the logger writes it, under its log and its place there, so a
 * record written again changes nothing. A record that can't be read is kept too, as what went
 * wrong reading it, and so is one the index refuses, as why it was refused, so neither holds up the
 * records after it. When the index is new, such as after OpenSearch lost it, [buildIfNew] writes
 * everything the logs still hold, since the group would only carry on from where it got to. Only
 * the node that sweeps builds it, since every node would write the same, and it checks every
 * [checkBuiltEvery], since the index can be lost while the nodes run.
 *
 * @param logs every log to keep
 * @param index where the records are kept
 * @param serviceLog where a batch that fails, and a record that's refused, is reported
 * @param clock the time, which a failure is reported at
 * @param pollInterval how long to wait for records, and how long to wait after a batch or the first
 * build that failed
 * @param gatherFor how long to wait after writing a batch that wasn't full, so the records that
 * arrive meanwhile go in the next one
 * @param sweeper whether this node is the one that builds the index
 * @param checkBuiltEvery how often the node that sweeps checks that the index has been built
 */
class IndexedRecords(
    private val logs: List<EventLog<*>>,
    private val index: RecordIndex,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now,
    private val pollInterval: Duration = 1.seconds,
    private val gatherFor: Duration = 1.seconds,
    private val sweeper: Sweeper = SoleSweeper,
    private val checkBuiltEvery: Duration = 1.minutes
) : Records {
    // Each log's consumer, by the log's name
    private val consumers: Map<String, EventConsumer<*>> = logs.associate { it.name to it.consumer(GROUP) }

    /** Finds the records with [correlationId] in the index, oldest first */
    override suspend fun findByCorrelationId(correlationId: Uuid, after: RecordCursor?, size: Int): Page<RecordView, RecordCursor> =
        index.findByCorrelationId(correlationId.toString(), after?.toPlace(), size).toPage()

    /** Finds the records for [actor] in the index, newest first */
    override suspend fun findByActor(actor: Actor, after: RecordCursor?, size: Int): Page<RecordView, RecordCursor> =
        index.findByActor(actor.toString(), after?.toPlace(), size).toPage()

    /**
     * Writes everything that's waiting in each log.
     *
     * @return how many records it wrote
     */
    suspend fun runOnce(): Int = consumers.values.sumOf { consumer -> indexBatch(consumer, Duration.ZERO).sumOf { it.size } }

    /**
     * Keeps writing each log's records until the scope is cancelled, reading the logs side by side,
     * and, on the node that sweeps, builds the index beside them whenever it's new. After writing a
     * batch that wasn't full it waits [gatherFor] before reading the log again. A batch that fails is
     * reported, and tried again after [pollInterval], while the other logs carry on. A build that
     * fails is reported too, and tried again after [pollInterval], then twice as long each time it
     * fails again, up to [checkBuiltEvery].
     *
     * @param scope what the writing runs in
     * @return the writing's job
     */
    fun launchIn(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) {
        // Beside the group, since it reads every log from the start, which can take a while. A build
        // that failed is tried again sooner than the next check.
        launch {
            var retryIn = pollInterval
            while (true) {
                if (!sweeper.sweepsHere() || tryToBuild()) {
                    retryIn = pollInterval
                    delay(checkBuiltEvery)
                }
                else {
                    delay(retryIn)
                    // Each try reads every log from the start, so one that keeps failing is tried less often
                    retryIn = minOf(retryIn * 2, checkBuiltEvery)
                }
            }
        }
        consumers.forEach { (name, consumer) ->
            launch {
                keepRunning(
                    pause = pollInterval,
                    report = { e -> serviceLog.recordEvent(RecordIndexingFailed(clock(), name, cause = e)) }
                ) {
                    // A poll answers as soon as anything is there, so under load each would be
                    // a request to the index for a few records, and the search can wait a second.
                    // A partition whose list came back full has more waiting, so the next is read
                    // straight away.
                    val batch = indexBatch(consumer, pollInterval)
                    if (batch.isNotEmpty() && batch.none { records -> records.size >= BATCH_SIZE }) {
                        delay(gatherFor)
                    }
                }
            }
        }
    }

    /**
     * Writes every record the logs still hold, unless the index has been built. It goes by the
     * index's mark rather than whether it holds anything, since the group may already have written
     * some records to a new index.
     *
     * @return how many records it wrote, which is none if the index had been built
     */
    suspend fun buildIfNew(): Int =
        if (index.isBuilt()) {
            0
        }
        else {
            rebuild()
        }

    /** Builds the index if it's new, and says whether it's done, reporting a build that failed */
    private suspend fun tryToBuild(): Boolean =
        try {
            val _ = buildIfNew()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            serviceLog.recordEvent(RecordIndexingFailed(clock(), BUILD, cause = e))
            false
        }

    /** Writes every record the logs hold, a batch at a time, then marks the index built */
    private suspend fun rebuild(): Int {
        var written = 0
        for (log in logs) {
            var batch = mutableListOf<LogRecord<*>>()
            log.readAll().collect { record ->
                batch += record
                if (batch.size == BATCH_SIZE) {
                    write(batch)
                    written += batch.size
                    // A new list rather than clearing this one, which the index may still hold
                    batch = mutableListOf()
                }
            }
            write(batch)
            written += batch.size
        }
        index.markBuilt()
        index.refresh()
        return written
    }

    /**
     * Writes what [consumer] has ready, up to [BATCH_SIZE] from each partition, waiting up to [wait]
     * for something, and acknowledges it once it's written, so a batch that fails comes again.
     * Returns what it wrote, a list for each partition, or none if nothing was ready.
     */
    private suspend fun <E : Any> indexBatch(consumer: EventConsumer<E>, wait: Duration): List<List<LogRecord<E>>> {
        val batch = consumer.poll(BATCH_SIZE, wait)
        val records = batch.flatten()
        write(records)
        records.forEach { record -> consumer.acknowledge(record) }
        return batch
    }

    /**
     * Writes [records] in one request, or one at a time if the index refuses it, so a record the
     * index won't take can't hold up the rest. Throws if the index can't take even what's kept in
     * place of one, since then it's the index that's failing, and the batch should come again.
     */
    private suspend fun write(records: List<LogRecord<*>>) {
        try {
            index.putAll(records.map { record -> documentOf(record) })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            records.forEach { record -> writeAlone(record) }
        }
    }

    /**
     * Writes [record] on its own, or if the index refuses it, keeps it as one that can't be read,
     * saying why, and reports it once that's written
     */
    private suspend fun writeAlone(record: LogRecord<*>) {
        try {
            index.putAll(listOf(documentOf(record)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            index.putAll(listOf(documentOf(record.copy(event = Err(EventDecodeFailed("Couldn't be indexed: ${e.message}"))))))
            serviceLog.recordEvent(RecordIndexingFailed(clock(), record.log, cause = e))
        }
    }

    /**
     * [record] as the index keeps it, with its message as the logger writes it, or why it can't be
     * read. One whose message can't be written is reported, and kept as one that can't be read, so
     * it can't hold up the records after it.
     */
    private suspend fun documentOf(record: LogRecord<*>): RecordDocument {
        val written = try {
            JsonMessages.recordJson(record)
        } catch (e: Exception) {
            serviceLog.recordEvent(RecordIndexingFailed(clock(), record.log, cause = e))
            JsonMessages.recordJson(record.copy(event = Err(EventDecodeFailed("Couldn't be written: $e"))))
        }
        return RecordDocument(
            // Records written in the same millisecond are listed by their ID, so it sorts as the log does
            id = "${record.log}/${record.position.ordered()}",
            log = record.log,
            key = record.key,
            type = written.type,
            level = written.level,
            // One that doesn't say when it was written is kept at the start of time, so it lists first
            // and stays where it is each time it's written again, which the time it was found wouldn't
            writtenAt = record.writtenAt ?: Instant.fromEpochMilliseconds(0),
            correlationId = record.correlationId?.toString(),
            actor = record.actor?.toString(),
            via = record.via?.toString(),
            details = written.json
        )
    }

    private companion object {
        const val GROUP = "records"

        /** What a failed build is reported as, in place of a log's name */
        const val BUILD = "build"

        /** How many records are written at once */
        const val BATCH_SIZE = 500
    }
}

/** The place in the index that [RecordCursor] names */
private fun RecordCursor.toPlace(): RecordPlace = RecordPlace(writtenAt, id)

/** The index's page as the back office's */
private fun RecordPage.toPage(): Page<RecordView, RecordCursor> =
    Page(
        records.map { record ->
            RecordView(
                id = record.id,
                log = record.log,
                key = record.key,
                type = record.type,
                level = record.level,
                writtenAt = record.writtenAt,
                correlationId = record.correlationId?.let(Uuid::parseOrNull),
                actor = record.actor?.let(Actor::parse),
                via = record.via,
                details = record.details
            )
        },
        next?.let { place -> RecordCursor(place.writtenAt, place.id) }
    )
