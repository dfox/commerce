package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.unwrap
import kotlinx.coroutines.flow.toList

/**
 * Every event that reached [outbox], whether its relay has sent it to [log] yet or not. The outbox
 * is read first, so an event that's sent in between is read twice rather than missed.
 */
suspend fun <E : Any> recorded(log: EventLog<E>, outbox: InMemoryOutbox<E>): List<E> {
    val waiting = outbox.findPending().map { it.event }
    val sent = log.readAll().toList().map { it.event.unwrap() }
    return (sent + waiting).distinct()
}

/** The type of each record's event, such as "CartCreated", or for an operation the type it reports, such as "CartRefused" */
suspend fun EventLog<*>.types(): List<String> =
    readAll().toList().map { record ->
        when (val event = record.event.unwrap()) {
            is OperationRecord -> event.type
            else -> event.javaClass.simpleName
        }
    }
