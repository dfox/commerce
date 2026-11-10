package io.dfox.commerce.infrastructure.messaging

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An outbox in memory, like an outbox table: events wait here, in order, until the relay sends them */
class InMemoryOutbox<E>(val name: String) : Outbox<E> {

    data class Entry<E>(val id: Long, val event: E)

    private val entries = ArrayDeque<Entry<E>>()

    private var nextId = 1L

    private val _pending = MutableStateFlow(0)

    /** How many events are waiting to be sent */
    val pending: StateFlow<Int> = _pending.asStateFlow()

    override fun append(event: E) {
        synchronized(entries) {
            entries.addLast(Entry(nextId++, event))
            _pending.value = entries.size
        }
    }

    /** What's waiting, oldest first */
    fun findPending(): List<Entry<E>> = synchronized(entries) { entries.toList() }

    /** The oldest entry has been sent, if it's [id] */
    fun markSent(id: Long) {
        synchronized(entries) {
            if (entries.firstOrNull()?.id == id) {
                val _ = entries.removeFirst()
            }
            _pending.value = entries.size
        }
    }
}
