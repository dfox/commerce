package io.dfox.commerce.domain

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A context's outbox: the integration events it has published, in order. Each is written in the
 * same step as the change it describes, so a change can't happen without its event, or the other
 * way round. Subscribers read it from where they left off, so an event is delivered at least once,
 * however unreliable the signals that something is new.
 */
interface IntegrationEventLog<out E : IntegrationEvent> {
    /** Which context's log this is, such as "sales" */
    val name: String

    /** The position of the latest event, or 0 if there are none. Waiting on it is only a hint. */
    val head: StateFlow<Long>

    /** Each event as it's appended, for logging. Like any flow, it can drop events. */
    val appended: SharedFlow<Positioned<E>>

    /** Up to [limit] events after [position], in order. Empty if there are none yet. */
    suspend fun readAfter(position: Long, limit: Int): List<Positioned<E>>
}
