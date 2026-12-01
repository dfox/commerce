package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.messaging.CorrelationId
import org.apache.kafka.common.header.Headers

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
