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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A handler threw, which is a bug, and the record will be tried again */
data class SubscriptionHandlerFailed(
    override val createdAt: Instant,
    val subscription: String,
    val record: LogRecord,
    override val cause: Exception
): ServiceFailure

/**
 * Hands each event in [log] to [handle], as the consumer group [name]. It says only what happened
 * to each record, handled or to be tried again, and the log decides how: when to retry, and when
 * to park one that keeps failing. Every event can arrive more than once, so [handle] must be safe
 * to run twice. A handler that throws, and a record that's parked, are reported to [serviceLog].
 */
class Subscription<E : IntegrationEvent>(
    val name: String,
    private val log: EventLog,
    private val codec: EventCodec<E>,
    private val serviceLog: ServiceLog,
    private val pollInterval: Duration = 1.seconds,
    private val clock: () -> Instant = ::now,
    private val handle: suspend (E) -> Result<Unit, ServiceError>
) {
    private val consumer = log.consumer(name)

    /** What a run did: how many events it handled, and whether one failed */
    data class Run(val handled: Int, val failed: Boolean)

    /**
     * Handles what's ready, up to [batchSize] from each partition. A failure stops the rest of its
     * partition, so that records with the same key are never handled out of order.
     */
    suspend fun runOnce(batchSize: Int = 100): Run {
        var handled = 0
        var failed = false
        for (records in consumer.poll(batchSize)) {
            for (record in records) {
                val error = attempt(record)
                if (error == null) {
                    consumer.acknowledge(record)
                    handled += 1
                }
                else {
                    consumer.retryLater(record, error)?.let { parked -> serviceLog.recordEvent(parked) }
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
            parked = progress.parked,
            lastError = progress.lastError,
            partitions = progress.partitions
        )
    }

    /**
     * Keeps handling events until [scope] is cancelled. It waits for the log to grow, or for a
     * record to be due again, but those are only hints: it polls every [pollInterval] as well.
     */
    fun launchIn(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) {
        while (true) {
            val seen = log.size.value
            val _ = runOnce()
            val untilRetry = consumer.nextRetryAt()?.let { it - clock() }?.coerceAtLeast(Duration.ZERO)
            val wait = untilRetry?.coerceAtMost(pollInterval) ?: pollInterval
            val _ = withTimeoutOrNull(wait) { log.size.first { it > seen } }
        }
    }

    /** Why handling [record] failed, or null if it succeeded. A record that can't be read fails too. */
    private suspend fun attempt(record: LogRecord): String? =
        try {
            codec.decode(record.value).andThen { event -> handle(event) }.getError()?.toString()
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
