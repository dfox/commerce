package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.service.PartitionProgress
import io.dfox.commerce.service.ServiceEvent
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * One consumer group's view of a log. It says what happened to each record, and the log decides
 * how to carry that out: Kafka commits an offset or seeks back, Pulsar acknowledges or negatively
 * acknowledges, and each has its own way to retry and to set aside a record that keeps failing, as a dead letter.
 */
interface EventConsumer<E : Any> {
    /** The consumer group's name, which the log remembers its place under */
    val group: String

    /**
     * Reads records that the group hasn't finished. A record that's neither acknowledged nor
     * retried comes again on the next poll.
     *
     * @param max the most records to read from each partition
     * @param wait how long to wait, if nothing is ready, for a record to arrive or for one to be
     * due again
     * @return the records in lists that must each be handled in order, such as one partition's, so
     * a failure stops the rest of its list, or an empty list if nothing was ready in time
     */
    suspend fun poll(max: Int, wait: Duration = Duration.ZERO): List<List<LogRecord<E>>>

    /**
     * Says a record was handled, so it won't be delivered again.
     *
     * @param record the record
     */
    suspend fun acknowledge(record: LogRecord<E>)

    /**
     * Says a record failed, so it's delivered again later. After too many failures the log sets it
     * aside as a dead letter, so that the records behind it can go on, leaving it where it is in
     * the log, for a person to look at and replay.
     *
     * @param record the record
     * @param reason why it failed
     * @return the record set aside, if this failure was its last, or null if it will be delivered
     * again
     */
    suspend fun retryLater(record: LogRecord<E>, reason: String): EventDeadLettered?

    /**
     * Finds how far the group has got through the log.
     *
     * @return the group's backlog, overall and in each partition
     */
    suspend fun progress(): ConsumerProgress
}

/**
 * How far a consumer group has got through a log.
 *
 * @property backlog how many records it still has to handle
 * @property lastError the reason for the latest failure, or null if no record is waiting to be tried again
 * @property partitions how far it has got in each partition
 */
data class ConsumerProgress(
    val backlog: Long,
    val lastError: String?,
    val partitions: List<PartitionProgress>
)

/**
 * A record failed too many times, so the log set it aside, and the group moved past it. A person
 * has to look at it, so the subscription records it as a dead letter.
 *
 * @property createdAt when the log set it aside
 * @property group the consumer group that gave up on it
 * @property record the record
 * @property attempts how many times it failed
 * @property lastError why it failed the last time
 */
data class EventDeadLettered(
    override val createdAt: Instant,
    val group: String,
    val record: LogRecord<*>,
    val attempts: Int,
    val lastError: String
): ServiceEvent
