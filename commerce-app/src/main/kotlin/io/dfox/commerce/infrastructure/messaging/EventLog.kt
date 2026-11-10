package io.dfox.commerce.infrastructure.messaging

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * A topic of events, as a broker holds them, such as on Kafka or Pulsar. Records with the
 * same key keep their order. Each consumer group reads at its own pace, and the log remembers how
 * far each has got, as a broker does, so a consumer that's made again carries on where it left off.
 */
interface EventLog {
    /** The topic's name, such as "sales" or "carts" */
    val name: String

    /** How many records it has ever had, which only goes up. Waiting on it is only a hint. */
    val size: StateFlow<Long>

    suspend fun publish(key: String, value: String)

    /** A consumer in [group], which reads from the start the first time */
    fun consumer(group: String): EventConsumer

    /** Every record it still holds, for building a read model again from the start */
    suspend fun readAll(): List<LogRecord>

    /**
     * Up to [recent] records from the end of each partition, and then each new one, for as long as
     * it's collected. It belongs to no group, so nothing remembers how far it got, as a live view needs.
     */
    fun follow(recent: Int): Flow<LogRecord>
}
