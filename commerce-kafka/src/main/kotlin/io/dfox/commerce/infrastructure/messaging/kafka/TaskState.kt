package io.dfox.commerce.infrastructure.messaging.kafka

/**
 * What the task that saves an aggregate's partition holds, for a check that spans aggregates, such
 * as one open reservation for each holder. Aggregates that such a check spans share a partition,
 * since their IDs are made to, so the one task holds them all.
 */
internal interface TaskState<S : Any> {
    /** The aggregate with [key], or null if there's none */
    fun aggregate(key: String): S?

    /** The note an earlier save left under [name], or null if there's none */
    fun note(name: String): String?
}
