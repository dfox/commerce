package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getError
import io.dfox.commerce.domain.IntegrationEvent
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.SubscriptionStatus
import io.dfox.commerce.service.now
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
 * Hands each event in [log] to [handle], as the consumer group [name]. It says only what happened
 * to each record, handled or to be tried again, and the log decides how: when to retry, and when
 * to set one that keeps failing aside as a dead letter. Every event can arrive more than once, so [handle] must be safe
 * to run twice. A handler that throws, and a record that becomes a dead letter, are reported to [serviceLog].
 */
class Subscription<E : IntegrationEvent> private constructor(
    val name: String,
    private val log: EventLog<E>,
    private val serviceLog: ServiceLog,
    private val pollInterval: Duration,
    private val clock: () -> Instant,
    private val handle: suspend (LogRecord<E>, E) -> Result<Unit, ServiceError>
) {
    constructor(
        name: String,
        log: EventLog<E>,
        serviceLog: ServiceLog,
        pollInterval: Duration = 1.seconds,
        clock: () -> Instant = ::now,
        handle: suspend (E) -> Result<Unit, ServiceError>
    ) : this(name, log, serviceLog, pollInterval, clock, { _: LogRecord<E>, event: E -> handle(event) })

    private val consumer = log.consumer(name)

    /** What a run did: how many events it handled, and whether one failed */
    data class Run(val handled: Int, val failed: Boolean)

    /**
     * Handles what's ready, up to [batchSize] from each partition, waiting up to [wait] if nothing
     * is. A failure stops the rest of its partition, so that records with the same key are never
     * handled out of order.
     */
    suspend fun runOnce(batchSize: Int = 100, wait: Duration = Duration.ZERO): Run {
        var handled = 0
        var failed = false
        for (records in consumer.poll(batchSize, wait)) {
            for (record in records) {
                val error = attempt(record)
                if (error == null) {
                    consumer.acknowledge(record)
                    handled += 1
                }
                else {
                    consumer.retryLater(record, error)?.let { deadLetter -> serviceLog.recordEvent(deadLetter) }
                    failed = true
                    break
                }
            }
        }
        return Run(handled, failed)
    }

    suspend fun status(): SubscriptionStatus {
        val progress = consumer.progress()
        return SubscriptionStatus(
            name,
            source = log.name,
            backlog = progress.backlog,
            deadLetters = progress.deadLetters,
            lastError = progress.lastError,
            partitions = progress.partitions
        )
    }

    /**
     * Keeps handling events until [scope] is cancelled. The log wakes it when a record arrives or
     * is due again, but that's only a hint: it polls every [pollInterval] as well.
     */
    fun launchIn(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) {
        while (true) {
            val _ = runOnce(wait = pollInterval)
        }
    }

    /** Why handling [record] failed, or null if it succeeded. A record that can't be read fails too. */
    private suspend fun attempt(record: LogRecord<E>): String? =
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

    companion object {
        /**
         * A subscription whose [handle] is given each record with its event, for a handler that
         * keeps track of where it has got to in [log], so that it can pass over what it has done
         */
        fun <E : IntegrationEvent> withRecords(
            name: String,
            log: EventLog<E>,
            serviceLog: ServiceLog,
            handle: suspend (LogRecord<E>, E) -> Result<Unit, ServiceError>
        ): Subscription<E> = Subscription(name, log, serviceLog, 1.seconds, ::now, handle)
    }
}
