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
     * Adds an event under its key, with the [CorrelationId], [io.dfox.commerce.service.Actor] and
     * [Via] in the caller's context, if any.
     *
     * @param event the event
     * @return where it went, once the log has it
     */
    @IgnorableReturnValue
    suspend fun publish(event: E): LogPosition

    /**
     * Finds the stream an event goes to when it's published, which is the same for every event
     * with the same key.
     *
     * @param event the event
     * @return the stream, as its position will name it
     */
    fun streamOf(event: E): String

    /**
     * Finds the stream that events with a key go to.
     *
     * @param key the key, such as an aggregate's ID
     * @return the stream
     */
    fun streamOfKey(key: String): String

    /**
     * Lists the log's streams.
     *
     * @return every stream of the log
     */
    fun streams(): List<String>

    /**
     * Reads a position back from text.
     *
     * @param encoded the position, as [LogPosition.encoded] wrote it
     * @return the position it names
     * @throws IllegalArgumentException if it isn't one of this log's positions, which indicates a bug
     */
    fun positionOf(encoded: String): LogPosition

    /**
     * Reads one record. It belongs to no group, so reading it moves no one's place.
     *
     * @param position where the record is
     * @return the record, or null if the log no longer holds one there, such as one that
     * retention dropped
     */
    suspend fun read(position: LogPosition): LogRecord<E>?

    /**
     * Makes a consumer in a group, which reads from the start the first time. The consumers in a
     * group, on every node, share its streams out between them, as they join and leave, and one
     * that's given a stream reads it from where the group got to in it.
     *
     * @param group the group's name
     * @return the consumer
     */
    fun consumer(group: String): EventConsumer<E>

    /**
     * Reads every record the log still holds, for building a read model again, from the start or
     * from where it got to.
     *
     * Records are read a batch at a time as they're collected, so a long topic needn't fit in
     * memory. It stops at the end each partition had when collecting began, so it always finishes,
     * and leaves anything published after that to a consumer.
     *
     * @param after at most one position for each stream to read on from, where a stream with none
     * is read from the start
     * @param streams which streams to read, such as only the one an entity's events are in
     * @return the records, in order within each stream
     */
    fun readAll(after: Collection<LogPosition> = emptyList(), streams: (String) -> Boolean = { true }): Flow<LogRecord<E>>

    /**
     * Follows the log's newest records, for as long as the flow is collected. It belongs to no
     * group, so nothing remembers how far it got, as a live view needs.
     *
     * @param recent how many records from the end of each partition to start with
     * @return those records, and then each new one
     */
    fun follow(recent: Int): Flow<LogRecord<E>>
}
