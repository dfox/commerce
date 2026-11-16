package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.messaging.EventLog
import org.apache.kafka.common.header.Headers

/** The epoch a claim marker carries, or null if the record with [headers] isn't one */
internal fun claimIn(headers: Headers): Long? =
    headers.lastHeader(CLAIM_HEADER)?.value()?.let { String(it).toLong() }

/** The epoch the record with [headers] was written with, or [EventLog.UNFENCED] if it wasn't */
internal fun epochIn(headers: Headers): Long =
    headers.lastHeader(EPOCH_HEADER)?.value()?.let { String(it).toLong() } ?: EventLog.UNFENCED

/** The Avro type the record with [headers] holds, or null if it doesn't say */
internal fun typeIn(headers: Headers): String? =
    headers.lastHeader(TYPE_HEADER)?.value()?.let { String(it) }
