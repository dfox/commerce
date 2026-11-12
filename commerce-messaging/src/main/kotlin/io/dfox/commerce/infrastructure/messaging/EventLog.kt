package io.dfox.commerce.infrastructure.messaging

import kotlinx.coroutines.flow.Flow

/**
 * A topic of events, as a broker holds them, such as on Kafka or Pulsar. Records with the
 * same key keep their order. Each consumer group reads at its own pace, and the log remembers how
 * far each has got, as a broker does, so a consumer that's made again carries on where it left off.
 * How the events are written down is the log's own business, so a log in memory needn't write
 * them at all.
 *
 * The log fences off a node that lost a stream without knowing, such as one that was paused,
 * rather than the broker doing it. Each record carries the epoch its writer claimed the stream
 * with, and a node that takes a stream over writes a claim marker, with a later epoch, before
 * anything else. Every way of reading leaves out a record whose epoch is earlier than a claim
 * marker before it in its stream, as [StreamEpoch] says, unless it was written [UNFENCED], and
 * never delivers a claim marker. A
 * position carries the epoch in force where it is, so a reader that starts after one knows it.
 */
interface EventLog<E : Any> {
    /** The topic's name, such as "sales" or "carts" */
    val name: String

    /**
     * Adds [event] under its key, written with [epoch], and returns once the log has it, saying
     * where it went. A writer that claimed its stream gives the epoch it claimed it with, and one
     * that's never fenced, such as a report of what a service did, gives none.
     */
    @IgnorableReturnValue
    suspend fun publish(event: E, epoch: Long = UNFENCED): LogPosition

    /**
     * Writes a claim marker for [stream] carrying [epoch], which must be later than any it has
     * carried before, so that readers leave out what earlier owners write after it
     */
    suspend fun claim(stream: String, epoch: Long)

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
     * A consumer in [group], which reads from the start the first time. It reads only the streams
     * that [ownership] says this node owns, as they change, so that nodes share a group's work, and
     * a stream it takes over is read from where the group got to in it.
     */
    fun consumer(group: String, ownership: Ownership = SoleOwner): EventConsumer<E>

    /**
     * Every record it still holds after [after], for building a read model again, from the start
     * or from where it got to. [after] holds at most one position for each stream, and a stream
     * with none is read from the start. Records are read a batch at a time as they're collected, so
     * a long topic needn't fit in memory. It stops at the end each partition had when collecting
     * began, so it always finishes, and leaves anything published after that to a consumer. Only
     * the streams that [streams] accepts are read, such as those a node owns.
     */
    fun readAll(after: Collection<LogPosition> = emptyList(), streams: (String) -> Boolean = { true }): Flow<LogRecord<E>>

    /**
     * Up to [recent] records from the end of each partition, and then each new one, for as long as
     * it's collected. It belongs to no group, so nothing remembers how far it got, as a live view
     * needs. It starts without knowing which claim was in force, so it can show a record written
     * after a claim it began past.
     */
    fun follow(recent: Int): Flow<LogRecord<E>>

    companion object {
        /** The epoch of a record whose writer never claimed its stream, which any claim fences */
        const val UNFENCED = 0L
    }
}
