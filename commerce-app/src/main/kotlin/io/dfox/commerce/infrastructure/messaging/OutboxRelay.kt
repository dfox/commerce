package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.service.RelayStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Sends what's waiting in [outbox] to [log], in order, encoded by [codec]. An event is marked sent
 * only after the log has it, so one can be sent twice if the relay stops in between, which the
 * subscribers allow for. With a database and a broker, this would be Debezium reading the outbox
 * table, or a poller.
 */
class OutboxRelay<E : Any>(
    private val outbox: InMemoryOutbox<E>,
    private val log: EventLog,
    private val codec: EventCodec<E>,
    private val pollInterval: Duration = 1.seconds
) {
    private val lock = Mutex()

    /** Sends everything waiting, and returns how many it sent */
    suspend fun runOnce(): Int =
        lock.withLock {
            val pending = outbox.findPending()
            pending.forEach { entry ->
                log.publish(codec.keyOf(entry.event), codec.encode(entry.event))
                outbox.markSent(entry.id)
            }
            pending.size
        }

    fun status(): RelayStatus = RelayStatus(source = log.name, pending = outbox.pending.value)

    /** Keeps sending until [scope] is cancelled, waking when something is appended, or polling */
    fun launchIn(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) {
        while (true) {
            val _ = runOnce()
            val _ = withTimeoutOrNull(pollInterval) { outbox.pending.first { it > 0 } }
        }
    }
}
