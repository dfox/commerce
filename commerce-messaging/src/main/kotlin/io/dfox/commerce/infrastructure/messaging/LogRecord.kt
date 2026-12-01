package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Result

/**
 * Where a record is in its log. Only the log that made it understands it, as Kafka has an offset
 * in a partition and Pulsar has a MessageId, so everything else passes it back unread. It can be
 * kept as text, which its log reads back with [EventLog.positionOf], such as by a store that
 * remembers how far it has got through a log.
 */
interface LogPosition {
    /**
     * The part of the log that records are kept in order within, such as a Kafka partition, so
     * that the latest position in each part says how far a reader has got through the log
     */
    val stream: String

    /**
     * Writes the position as text, for its log to read back with [EventLog.positionOf].
     *
     * @return the position as text, which only its log can read
     */
    fun encoded(): String

    /**
     * Says whether this position has got as far as another in the same stream, such as a reader's
     * place having got as far as a record. Streams aren't in order with each other.
     *
     * @param other the position to compare with
     * @return true if this is [other], or comes after it, and false if it comes before it or is in
     * another stream
     */
    fun reaches(other: LogPosition): Boolean
}

/**
 * One record in a log.
 *
 * @property log the name of the log it's in
 * @property position where it is in the log
 * @property key the key it was published under, which it's kept in order by
 * @property event its event, or [EventDecodeFailed] if the log couldn't read it, such as one of a
 * type this reader doesn't know, so that the consumer can retry it and then set it aside as a dead
 * letter like any other failure, rather than the log dropping it
 * @property correlationId what ties it to the work it was published for, such as a request, or
 * null if it was published outside any, such as before the log kept them
 */
data class LogRecord<out E : Any>(
    val log: String,
    val position: LogPosition,
    val key: String,
    val event: Result<E, EventDecodeFailed>,
    val correlationId: CorrelationId?
)
