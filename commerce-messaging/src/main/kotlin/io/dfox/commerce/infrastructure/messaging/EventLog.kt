package io.dfox.commerce.infrastructure.messaging

import kotlinx.coroutines.flow.Flow

/**
 * A topic of events, as a broker holds them, such as on Kafka or Pulsar. Records with the
 * same key keep their order. Each consumer group reads at its own pace, and the log remembers how
 * far each has got, as a broker does, so a consumer that's made again carries on where it left off.
 * How the events are written down is the log's own business, so what uses a log never sees how.
 */
interface EventLog<E : Any> {
    /** The topic's name, such as "sales" or "carts" */
    val name: String

    /**
     * Adds [event] under its key, with the [CorrelationId] in the caller's context, if any, and
     * returns once the log has it, saying where it went
     */
    @IgnorableReturnValue
    suspend fun publish(event: E): LogPosition

    /**
     * The stream that [event] goes to when it's published, as its position will name it, which is
     * the same for every event with the same key
     */
    fun streamOf(event: E): String

    /** The stream that events with [key] go to, such as an aggregate's ID */
    fun streamOfKey(key: String): String

    /** Every stream of the log */
    fun streams(): List<String>

    /**
     * The position that [encoded] names, as [LogPosition.encoded] wrote it
     *
     * @throws IllegalArgumentException if it isn't one of this log's positions, which indicates a bug
     */
    fun positionOf(encoded: String): LogPosition

    /**
     * The record at [position], or null if the log no longer holds one there, such as one that
     * retention dropped. It belongs to no group, so reading it moves no one's place.
     */
    suspend fun read(position: LogPosition): LogRecord<E>?

    /**
     * A consumer in [group], which reads from the start the first time. The consumers in a group,
     * on every node, share its streams out between them, as they join and leave, and one that's
     * given a stream reads it from where the group got to in it.
     */
    fun consumer(group: String): EventConsumer<E>

    /**
     * Every record it still holds after [after], for building a read model again, from the start
     * or from where it got to. [after] holds at most one position for each stream, and a stream
     * with none is read from the start. Records are read a batch at a time as they're collected, so
     * a long topic needn't fit in memory. It stops at the end each partition had when collecting
     * began, so it always finishes, and leaves anything published after that to a consumer. Only
     * the streams that [streams] accepts are read, such as the one an entity's events are in.
     */
    fun readAll(after: Collection<LogPosition> = emptyList(), streams: (String) -> Boolean = { true }): Flow<LogRecord<E>>

    /**
     * Up to [recent] records from the end of each partition, and then each new one, for as long as
     * it's collected. It belongs to no group, so nothing remembers how far it got, as a live view
     * needs.
     */
    fun follow(recent: Int): Flow<LogRecord<E>>
}
