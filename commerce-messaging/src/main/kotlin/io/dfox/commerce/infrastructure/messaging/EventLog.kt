package io.dfox.commerce.infrastructure.messaging

import kotlinx.coroutines.flow.Flow

/**
 * A topic of events, as a broker holds them, such as on Kafka or Pulsar. Records with the
 * same key keep their order. Each consumer group reads at its own pace, and the log remembers how
 * far each has got, as a broker does, so a consumer that's made again carries on where it left off.
 * How the events are written down is the log's own business, so a log in memory needn't write
 * them at all.
 */
interface EventLog<E : Any> {
    /** The topic's name, such as "sales" or "carts" */
    val name: String

    /** Adds [event] under its key, and returns once the log has it */
    suspend fun publish(event: E)

    /** A consumer in [group], which reads from the start the first time */
    fun consumer(group: String): EventConsumer<E>

    /**
     * Every record it still holds, for building a read model again from the start. Records are read
     * a batch at a time as they're collected, so a long topic needn't fit in memory. It stops at the
     * end each partition had when collecting began, so it always finishes, and leaves anything
     * published after that to a consumer.
     */
    fun readAll(): Flow<LogRecord<E>>

    /**
     * Up to [recent] records from the end of each partition, and then each new one, for as long as
     * it's collected. It belongs to no group, so nothing remembers how far it got, as a live view needs.
     */
    fun follow(recent: Int): Flow<LogRecord<E>>
}
