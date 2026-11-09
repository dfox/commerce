package io.dfox.commerce.infrastructure

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import io.dfox.commerce.domain.IntegrationEvent
import io.dfox.commerce.domain.IntegrationEventLog
import io.dfox.commerce.domain.Positioned
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.ServiceFailure
import io.dfox.commerce.service.SubscriptionStatus
import io.dfox.commerce.service.eventFlow
import io.dfox.commerce.service.now
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A handler threw, which is a bug, and the event will be tried again */
data class SubscriptionHandlerFailed(
    override val createdAt: Instant,
    val subscription: String,
    val position: Long,
    override val cause: Exception
): ServiceFailure

/**
 * An event failed [attempts] times, so it was set aside and the subscription moved past it. A
 * person has to look at it, which in a real system would be a dead-letter queue.
 */
data class EventParked(
    override val createdAt: Instant,
    val subscription: String,
    val position: Long,
    val event: IntegrationEvent,
    val attempts: Int,
    val lastError: String
): ServiceEvent

/**
 * Hands each event in [log] to [handle], in order, from where it left off. Its checkpoint only
 * moves past an event once [handle] succeeds, so every event is handled at least once, and
 * [handle] must be safe to run twice. An event that fails is tried again after [retryDelay],
 * doubling each time up to [maxRetryDelay], which rides out an outage of a minute or so. After
 * [maxAttempts] it's set aside, so one bad event can't stop everything behind it. The checkpoint
 * is in memory, so a restart starts from the beginning, which handling twice makes harmless.
 */
class Subscription<E : IntegrationEvent>(
    val name: String,
    private val log: IntegrationEventLog<E>,
    private val pollInterval: Duration = 1.seconds,
    private val retryDelay: Duration = 200.milliseconds,
    private val maxRetryDelay: Duration = 30.seconds,
    private val maxAttempts: Int = 10,
    private val clock: () -> Instant = ::now,
    private val handle: suspend (E) -> Result<Unit, ServiceError>
) {
    private val lock = Mutex()

    private var checkpoint = 0L

    private var attempts = 0

    private var lastError: String? = null

    private val parked = mutableListOf<Positioned<E>>()

    private val _problems = eventFlow<ServiceEvent>()

    /** Handlers that threw, and events that were parked, for the log */
    val problems: SharedFlow<ServiceEvent> = _problems.asSharedFlow()

    /** What a run did: how many events it handled, and whether it stopped at one that failed */
    data class Run(val handled: Int, val stoppedAtFailure: Boolean)

    /** Handles what's new, up to one batch, stopping at the first event that fails */
    suspend fun runOnce(batchSize: Int = 100): Run =
        lock.withLock {
            var handled = 0
            for (entry in log.readAfter(checkpoint, batchSize)) {
                val error = attempt(entry)
                if (error == null) {
                    checkpoint = entry.position
                    attempts = 0
                    lastError = null
                    handled += 1
                }
                else if (++attempts >= maxAttempts) {
                    park(entry, error)
                }
                else {
                    lastError = error
                    return@withLock Run(handled, stoppedAtFailure = true)
                }
            }
            Run(handled, stoppedAtFailure = false)
        }

    fun status(): SubscriptionStatus =
        SubscriptionStatus(
            name,
            source = log.name,
            checkpoint,
            head = log.head.value,
            parked = parked.size,
            lastError
        )

    /**
     * Keeps handling events until [scope] is cancelled. It waits for the log to grow, but that
     * signal is only a hint: polling every [pollInterval] catches anything it missed.
     */
    fun launchIn(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) {
        while (true) {
            if (runOnce().stoppedAtFailure) {
                delay(nextRetryDelay())
            }
            else {
                val _ = withTimeoutOrNull(pollInterval) { log.head.first { it > checkpoint } }
            }
        }
    }

    /** Twice as long after each failure of the same event, up to [maxRetryDelay] */
    private suspend fun nextRetryDelay(): Duration =
        lock.withLock {
            (retryDelay * (1 shl (attempts - 1).coerceIn(0, 20))).coerceAtMost(maxRetryDelay)
        }

    /** Why handling [entry] failed, or null if it succeeded */
    private suspend fun attempt(entry: Positioned<E>): String? =
        try {
            handle(entry.event).getError()?.toString()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val _ = _problems.tryEmit(SubscriptionHandlerFailed(clock(), name, entry.position, e))
            e.toString()
        }

    private fun park(entry: Positioned<E>, error: String) {
        parked.add(entry)
        val _ = _problems.tryEmit(EventParked(clock(), name, entry.position, entry.event, attempts, error))
        checkpoint = entry.position
        attempts = 0
        lastError = error
    }
}
