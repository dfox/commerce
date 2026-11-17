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

/** A handler threw, which is a bug, and the record will be tried again */
data class SubscriptionHandlerFailed(
    override val createdAt: Instant,
    val subscription: String,
    val record: LogRecord<*>,
    override val cause: Exception
): ServiceFailure

/**
 * Reading or acknowledging records threw, such as when the broker restarted, and the subscription
 * carries on after a pause, reading again whatever it hadn't acknowledged
 */
data class SubscriptionRunFailed(
    override val createdAt: Instant,
    val subscription: String,
    override val cause: Exception
): ServiceFailure

/** The log set a record aside, but recording it as a dead letter failed, which is a bug or an outage */
data class DeadLetterRecordFailed(
    override val createdAt: Instant,
    val subscription: String,
    val record: LogRecord<*>,
    override val cause: Exception
): ServiceFailure

/**
 * Hands each event in [log] to [handle], as the consumer group [name]. It says only what happened
 * to each record, handled or to be tried again, and the log decides how: when to retry, and when
 * to set one that keeps failing aside as a dead letter, which goes to [deadLetters] for a person to
 * look at. Every event can arrive more than once, or be replayed long after, so [handle] must be
 * safe to run twice and must check the current state. A handler that throws, and a record that
 * becomes a dead letter, are reported to [serviceLog]. Each record is handled with the
 * [CorrelationId] it was published with, so what the handler causes carries it too, or with a new
 * one if it has none.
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

    /** What a run did: how many events it handled, and whether one failed */
    data class Run(val handled: Int, val failed: Boolean)

    /**
     * Handles what's ready, up to [batchSize] from each partition, waiting up to [wait] if nothing
     * is. Partitions are handled at the same time, since a handler's saves mostly wait, and one
     * partition at a time fell behind under load. Each partition's records are still handled in
     * order, and a failure stops the rest of its partition, so that records with the same key are
     * never handled out of order.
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
     * Reads the record at [position] in its log afresh and handles it once, for a person replaying
     * a dead letter. It's neither retried nor acknowledged, since the group has moved past it.
     */
    suspend fun replay(position: String): Result<Unit, ReplayFailure> {
        val record = log.read(log.positionOf(position)) ?: return Err(ReplayFailure("${log.name} no longer holds $position"))
        return attempt(record)?.let { reason -> Err(ReplayFailure(reason)) } ?: Ok(Unit)
    }

    /** The log this reads, such as "sales" */
    val source: String
        get() = log.name

    /** How far it has got through [source] */
    suspend fun progress(): ConsumerProgress = consumer.progress()

    /**
     * Keeps handling events until [scope] is cancelled. The log wakes it when a record arrives or
     * is due again, but that's only a hint: it polls every [pollInterval] as well. A run that
     * throws is reported as [SubscriptionRunFailed], and it tries again after [pollInterval].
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

    companion object {
        /**
         * A subscription whose [handle] is given each record with its event, for a handler that
         * keeps track of where it has got to in [log], so that it can pass over what it has done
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
