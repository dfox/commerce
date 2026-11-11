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
    val group: String

    /**
     * Records that the group hasn't finished, up to [max] from each partition. Each list must be
     * handled in order, such as one partition's records, so a failure stops the rest of its list.
     * A record that's neither acknowledged nor retried comes again on the next poll. If nothing is
     * ready, it waits up to [wait] for a record to arrive or for one to be due again.
     */
    suspend fun poll(max: Int, wait: Duration = Duration.ZERO): List<List<LogRecord<E>>>

    /** [record] was handled, so it won't be delivered again */
    suspend fun acknowledge(record: LogRecord<E>)

    /**
     * [record] failed, for [reason], so it's delivered again later. After too many failures the
     * log sets it aside as a dead letter, so that the records behind it can go on, and says so,
     * leaving the record where it is in the log, for a person to look at and replay.
     */
    suspend fun retryLater(record: LogRecord<E>, reason: String): EventDeadLettered?

    suspend fun progress(): ConsumerProgress
}

/** How far a group has got: [backlog] records still to handle, of which [partitions] has the detail */
data class ConsumerProgress(
    val backlog: Long,
    val lastError: String?,
    val partitions: List<PartitionProgress>
)

/**
 * A record failed [attempts] times, so the log set it aside, and the group moved past it. A
 * person has to look at it, so the subscription records it as a dead letter.
 */
data class EventDeadLettered(
    override val createdAt: Instant,
    val group: String,
    val record: LogRecord<*>,
    val attempts: Int,
    val lastError: String
): ServiceEvent
