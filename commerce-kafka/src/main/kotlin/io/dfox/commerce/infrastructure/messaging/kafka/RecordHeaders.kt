package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.dfox.commerce.infrastructure.messaging.Via
import io.dfox.commerce.service.Actor
import org.apache.kafka.common.header.Headers
import kotlin.coroutines.CoroutineContext

/**
 * Reads the Avro type a record holds.
 *
 * @param headers the record's headers
 * @return the type, or null if they don't say
 */
internal fun typeIn(headers: Headers): String? =
    headers.lastHeader(TYPE_HEADER)?.value()?.let { String(it) }

/**
 * Reads the correlation ID a record was written with.
 *
 * @param headers the record's headers
 * @return the ID, or null if they don't say
 */
internal fun correlationIdIn(headers: Headers): CorrelationId? =
    headers.lastHeader(CORRELATION_ID_HEADER)?.value()?.let { CorrelationId.parse(String(it)) }

/**
 * Reads who started the work a record was written for.
 *
 * @param headers the record's headers
 * @return the actor, or null if they don't say
 */
internal fun actorIn(headers: Headers): Actor? =
    headers.lastHeader(ACTOR_HEADER)?.value()?.let { Actor.parse(String(it)) }

/**
 * Reads the subscription or job a record was written through.
 *
 * @param headers the record's headers
 * @return its [Via], or null if they don't say
 */
internal fun viaIn(headers: Headers): Via? =
    headers.lastHeader(VIA_HEADER)?.value()?.let { Via(String(it)) }

/**
 * The headers that say what work a record is written for: its [CorrelationId], [Actor] and [Via],
 * where [context] has them.
 *
 * @param context the coroutine context the record is written in
 * @return each header's name and value, leaving out those the context doesn't have
 */
internal fun workHeaders(context: CoroutineContext): List<Pair<String, String>> =
    listOfNotNull(
        context[CorrelationId]?.let { CORRELATION_ID_HEADER to it.toString() },
        context[Actor]?.let { ACTOR_HEADER to it.toString() },
        context[Via]?.let { VIA_HEADER to it.toString() }
    )
