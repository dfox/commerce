package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Result
import io.dfox.commerce.service.Actor
import io.dfox.commerce.service.Recorded
import kotlin.time.Instant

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
     * Writes the position as text that sorts in the order of its stream, for something that keeps
     * records outside the log, such as a search index, to list them in that order.
     *
     * @return the position as text, which sorts after the text of any earlier position in its stream
     */
    fun ordered(): String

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
 * @property actor who the work it was published for was started by, or null if that work named no
 * one
 * @property via the [Via] it was published through, or null if no subscription or job published it
 * @property writtenAt when it was written, as its writer stamped it, which for an aggregate's event
 * is when the command that saved it was sent, or null if the record doesn't say
 */
data class LogRecord<out E : Any>(
    val log: String,
    val position: LogPosition,
    val key: String,
    val event: Result<E, EventDecodeFailed>,
    val correlationId: CorrelationId?,
    val actor: Actor? = null,
    val via: Via? = null,
    val writtenAt: Instant? = null
) {
    /**
     * Gives the record's event with the work it was written for, as the back office shows it.
     *
     * @param event the record's event, once it has been read
     * @return [event], with the record's correlation ID, actor and via
     */
    fun <T : Any> recorded(event: T): Recorded<T> = Recorded(event, correlationId = correlationId?.value, actor, via = via?.name)
}
