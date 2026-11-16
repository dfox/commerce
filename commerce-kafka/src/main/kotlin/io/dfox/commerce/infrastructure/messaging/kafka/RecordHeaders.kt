package io.dfox.commerce.infrastructure.messaging.kafka

import org.apache.kafka.common.header.Headers

/** The Avro type the record with [headers] holds, or null if it doesn't say */
internal fun typeIn(headers: Headers): String? =
    headers.lastHeader(TYPE_HEADER)?.value()?.let { String(it) }
