package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.messaging.CorrelationId
import org.apache.kafka.common.header.Headers

/** The Avro type the record with [headers] holds, or null if it doesn't say */
internal fun typeIn(headers: Headers): String? =
    headers.lastHeader(TYPE_HEADER)?.value()?.let { String(it) }

/** The correlation ID the record with [headers] was written with, or null if it doesn't say */
internal fun correlationIdIn(headers: Headers): CorrelationId? =
    headers.lastHeader(CORRELATION_ID_HEADER)?.value()?.let { CorrelationId.parse(String(it)) }
