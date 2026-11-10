package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.unwrap

/**
 * Every event that reached [outbox], whether its relay has sent it to [log] yet or not. The outbox
 * is read first, so an event that's sent in between is read twice rather than missed.
 */
suspend fun <E : Any> recorded(log: EventLog, outbox: InMemoryOutbox<E>, codec: EventCodec<E>): List<E> {
    val waiting = outbox.findPending().map { it.event }
    val sent = log.readAll().map { codec.decode(it.value).unwrap() }
    return (sent + waiting).distinct()
}

/** The type in each record's envelope, such as "CartRefused" */
suspend fun EventLog.types(): List<String> =
    readAll().map { record -> JsonMessages.mapper.readTree(record.value)["type"].asText() }
