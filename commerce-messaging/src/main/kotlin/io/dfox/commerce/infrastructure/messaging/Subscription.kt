package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getError
import io.dfox.commerce.infrastructure.keepRunning
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.backoffice.ReplayFailure
import io.dfox.commerce.service.now
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * A subscription's handler threw, which is a bug, and the record will be tried again.
 *
 * @property createdAt when it threw
 * @property subscription the subscription's name
 * @property record the record it was handling
 * @property cause what it threw
 */
data class SubscriptionHandlerFailed(
    override val createdAt: Instant,
    val subscription: String,
    val record: LogRecord<*>,
    override val cause: Exception
): ServiceFailure

/**
 * Reading or acknowledging records threw, such as when the broker restarted, and the subscription
 * carries on after a pause, reading again whatever it hadn't acknowledged.
 *
 * @property createdAt when it threw
 * @property subscription the subscription's name
 * @property cause what it threw
 */
data class SubscriptionRunFailed(
    override val createdAt: Instant,
    val subscription: String,
    override val cause: Exception
): ServiceFailure

/**
 * The log set a record aside, but recording it as a dead letter failed, which is a bug or an outage.
 *
 * @property createdAt when recording it failed
 * @property subscription the subscription's name
 * @property record the record that was set aside
 * @property cause what recording it threw
 */
data class DeadLetterRecordFailed(
    override val createdAt: Instant,
    val subscription: String,
    val record: LogRecord<*>,
    override val cause: Exception
): ServiceFailure

/**
 * A consumer group that hands each event in a log to a handler, such as one context reacting to
 * another's events.
 *
 * It says only what happened to each record, handled or to be tried again, and the log decides
 * how: when to retry, and when to set one that keeps failing aside as a dead letter, for a person
 * to look at. Every event can arrive more than once, or be replayed long after, so the handler must
 * be safe to run twice and must check the current state. A handler that throws, and a record that
 * becomes a dead letter, are reported. Each record is handled with the [CorrelationId] it was
 * published with, so what the handler causes carries it too, or with a new one if it has none.
 *
 * @property name the consumer group's name, which the log remembers its place under
 */
class Subscription<E : Any> private constructor(
    val name: String,
    private val log: EventLog<E>,
    private val serviceLog: ServiceLog,
    private val deadLetters: DeadLetterRecorder,
    private val pollInterval: Duration,
    private val clock: () -> Instant,
    private val handle: suspend (LogRecord<E>, E) -> Result<Unit, ServiceError>
) {
    /**
     * Makes a subscription whose handler is given each event.
     *
     * @param name the consumer group's name
     * @param log the log it reads
     * @param serviceLog where a handler that throws, and a record set aside, are reported
     * @param deadLetters where a record that keeps failing is recorded
     * @param pollInterval how often it polls when the log hasn't woken it, and how long it pauses
     * after a run that throws
     * @param clock the time, which tests set
     * @param handle what to do with each event, which must be safe to run twice
     */
    constructor(
        name: String,
        log: EventLog<E>,
        serviceLog: ServiceLog,
        deadLetters: DeadLetterRecorder = DeadLetterRecorder.NONE,
        pollInterval: Duration = 1.seconds,
        clock: () -> Instant = ::now,
        handle: suspend (E) -> Result<Unit, ServiceError>
    ) : this(name, log, serviceLog, deadLetters, pollInterval, clock, { _: LogRecord<E>, event: E -> handle(event) })

    // Every node's subscription is a member of the same group, which shares the log's streams out between them
    private val consumer = log.consumer(name)

    /**
     * What a run of a subscription did.
     *
     * @property handled how many events it handled
     * @property failed whether one failed
     */
    data class Run(val handled: Int, val failed: Boolean)

    /**
     * Handles what's ready.
     *
     * Partitions are handled at the same time, since a handler's saves mostly wait, and one
     * partition at a time fell behind under load. Each partition's records are still handled in
     * order, and a failure stops the rest of its partition, so that records with the same key are
     * never handled out of order.
     *
     * @param batchSize the most records to handle from each partition
     * @param wait how long to wait if nothing is ready
     * @return how many events it handled, and whether one failed
     */
    suspend fun runOnce(batchSize: Int = 100, wait: Duration = Duration.ZERO): Run {
        val runs = coroutineScope {
            consumer.poll(batchSize, wait).map { records -> async { runInOrder(records) } }.awaitAll()
        }
        return Run(handled = runs.sumOf { it.handled }, failed = runs.any { it.failed })
    }

    /** Handles one partition's [records] in turn, stopping at the first that fails */
    private suspend fun runInOrder(records: List<LogRecord<E>>): Run {
        var handled = 0
        for (record in records) {
            val error = attempt(record)
            if (error != null) {
                consumer.retryLater(record, error)?.let { deadLettered -> setAside(deadLettered) }
                return Run(handled, failed = true)
            }
            consumer.acknowledge(record)
            handled += 1
        }
        return Run(handled, failed = false)
    }

    /**
     * Reads a record in its log afresh and handles it once, for a person replaying a dead letter.
     * It's neither retried nor acknowledged, since the group has moved past it.
     *
     * @param position where the record is, as [LogPosition.encoded] wrote it
     * @return nothing if it was handled, or a [ReplayFailure] saying why it wasn't, such as the log
     * no longer holding it
     */
    suspend fun replay(position: String): Result<Unit, ReplayFailure> {
        val record = log.read(log.positionOf(position)) ?: return Err(ReplayFailure("${log.name} no longer holds $position"))
        return attempt(record)?.let { reason -> Err(ReplayFailure(reason)) } ?: Ok(Unit)
    }

    /** The log this reads, such as "sales" */
    val source: String
        get() = log.name

    /**
     * Finds how far it has got through its log.
     *
     * @return its backlog, overall and in each partition
     */
    suspend fun progress(): ConsumerProgress = consumer.progress()

    /**
     * Keeps handling events until a scope is cancelled. The log wakes it when a record arrives or
     * is due again, but that's only a hint: it polls every [pollInterval] as well. A run that
     * throws is reported as [SubscriptionRunFailed], and it tries again after [pollInterval].
     *
     * @param scope the scope it runs in
     * @return the job it runs in
     */
    fun launchIn(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) {
        keepRunning(
            pause = pollInterval,
            report = { e -> serviceLog.recordEvent(SubscriptionRunFailed(clock(), name, cause = e)) }
        ) {
            val _ = runOnce(wait = pollInterval)
        }
    }

    /**
     * Reports that the log set [deadLettered]'s record aside, and records it as a dead letter. The
     * log has already moved past it, so if recording fails, the report is all that's left of it.
     */
    private suspend fun setAside(deadLettered: EventDeadLettered) {
        serviceLog.recordEvent(deadLettered)
        try {
            deadLetters.record(deadLettered)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            serviceLog.recordEvent(DeadLetterRecordFailed(clock(), name, deadLettered.record, cause = e))
        }
    }

    /**
     * Why handling [record] failed, or null if it succeeded. A record that can't be read fails too.
     * A handler that throws is reported with the record's correlation ID as well.
     */
    private suspend fun attempt(record: LogRecord<E>): String? =
        withContext(record.correlationId ?: CorrelationId.random()) {
            try {
                record.event.andThen { event -> handle(record, event) }.getError()?.toString()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val failure = SubscriptionHandlerFailed(
                    createdAt = clock(),
                    subscription = name,
                    record,
                    cause = e
                )
                serviceLog.recordEvent(failure)
                e.toString()
            }
        }

    /** Makes subscriptions in other ways than the constructor */
    companion object {
        /**
         * Makes a subscription whose handler is given each record with its event, for a handler
         * that keeps track of where it has got to in the log, so that it can pass over what it has
         * done.
         *
         * @param name the consumer group's name
         * @param log the log it reads
         * @param serviceLog where a handler that throws, and a record set aside, are reported
         * @param deadLetters where a record that keeps failing is recorded
         * @param handle what to do with each record and its event, which must be safe to run twice
         * @return the subscription
         */
        fun <E : Any> withRecords(
            name: String,
            log: EventLog<E>,
            serviceLog: ServiceLog,
            deadLetters: DeadLetterRecorder,
            handle: suspend (LogRecord<E>, E) -> Result<Unit, ServiceError>
        ): Subscription<E> = Subscription(name, log, serviceLog, deadLetters, 1.seconds, ::now, handle)
    }
}
