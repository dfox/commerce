package io.dfox.commerce.infrastructure

import io.dfox.commerce.domain.IntegrationEvent
import io.dfox.commerce.domain.IntegrationEventLog
import io.dfox.commerce.domain.Positioned
import io.dfox.commerce.service.eventFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A context's outbox, in memory. A repository appends to it while it holds the lock it saves
 * under, so the event is written in the same step as the change, as a database transaction would
 * write both. [append] never suspends, so it can be called from inside a lock.
 */
class InMemoryOutbox<E : IntegrationEvent>(override val name: String) : IntegrationEventLog<E> {

    private val entries = mutableListOf<Positioned<E>>()

    private val _head = MutableStateFlow(0L)

    override val head: StateFlow<Long> = _head.asStateFlow()

    private val _appended = eventFlow<Positioned<E>>()

    override val appended: SharedFlow<Positioned<E>> = _appended.asSharedFlow()

    fun append(event: E) {
        val entry = synchronized(entries) {
            Positioned(entries.size + 1L, event).also { entries.add(it) }
        }
        _head.value = entry.position
        val _ = _appended.tryEmit(entry)
    }

    override suspend fun readAfter(position: Long, limit: Int): List<Positioned<E>> =
        synchronized(entries) {
            entries.drop(position.toInt()).take(limit)
        }
}
