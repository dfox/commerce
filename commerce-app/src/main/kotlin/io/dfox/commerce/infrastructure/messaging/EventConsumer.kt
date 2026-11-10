package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.service.PartitionProgress
import io.dfox.commerce.service.ServiceEvent
import kotlin.time.Instant

/**
 * One consumer group's view of a log. It says what happened to each record, and the log decides
 * how to carry that out: Kafka commits an offset or seeks back, Pulsar acknowledges or negatively
 * acknowledges, and each has its own way to retry and to park a record that keeps failing.
 */
interface EventConsumer {
    val group: String

    /**
     * Records that the group hasn't finished, up to [max]. Each list must be handled in order,
     * such as one partition's records, so a failure stops the rest of its list.
     */
    suspend fun poll(max: Int): List<List<LogRecord>>

    /** [record] was handled, so it won't be delivered again */
    suspend fun acknowledge(record: LogRecord)

    /**
     * [record] failed, for [reason], so it's delivered again later. After too many failures the
     * log parks it, so that the records behind it can go on, and says so.
     */
    suspend fun retryLater(record: LogRecord, reason: String): EventParked?

    /** When a record that's waiting to be tried again is due, or null if none is */
    suspend fun nextRetryAt(): Instant?

    suspend fun progress(): ConsumerProgress
}

/** How far a group has got: [backlog] records still to handle, of which [partitions] has the detail */
data class ConsumerProgress(
    val backlog: Long,
    val parked: Int,
    val lastError: String?,
    val partitions: List<PartitionProgress>
)

/**
 * A record failed [attempts] times, so the log set it aside, and the group moved past it. A
 * person has to look at it, which with a broker would be on a dead-letter topic.
 */
data class EventParked(
    override val createdAt: Instant,
    val group: String,
    val record: LogRecord,
    val attempts: Int,
    val lastError: String
): ServiceEvent
