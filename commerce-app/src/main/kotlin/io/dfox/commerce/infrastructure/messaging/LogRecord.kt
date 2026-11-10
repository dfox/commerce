package io.dfox.commerce.infrastructure.messaging

/**
 * Where a record is in its log. Only the log that made it understands it, as Kafka has an offset
 * in a partition and Pulsar has a MessageId, so everything else passes it back unread.
 */
interface LogPosition

/** One event in [log], as its codec wrote it, which is [value], under [key] */
data class LogRecord(val log: String, val position: LogPosition, val key: String, val value: String)
