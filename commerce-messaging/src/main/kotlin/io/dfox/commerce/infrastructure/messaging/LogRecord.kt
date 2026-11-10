package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Result

/**
 * Where a record is in its log. Only the log that made it understands it, as Kafka has an offset
 * in a partition and Pulsar has a MessageId, so everything else passes it back unread.
 */
interface LogPosition

/**
 * One record in [log], under [key]. Its [event] is an error if the log couldn't read it, such as
 * one of a type this reader doesn't know, so that the consumer can retry and then park it like
 * any other failure, rather than the log dropping it.
 */
data class LogRecord<out E : Any>(
    val log: String,
    val position: LogPosition,
    val key: String,
    val event: Result<E, EventDecodeFailed>
)
