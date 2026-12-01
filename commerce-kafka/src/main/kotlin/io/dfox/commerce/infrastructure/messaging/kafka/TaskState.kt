package io.dfox.commerce.infrastructure.messaging.kafka

/**
 * What the task that saves an aggregate's partition holds, for a check that spans aggregates, such
 * as one open reservation for each holder. Aggregates that such a check spans share a partition,
 * since their IDs are made to, so the one task holds them all.
 */
internal interface TaskState<S : Any> {
    /**
     * Finds an aggregate in the task's partition.
     *
     * @param key the aggregate's key
     * @return the aggregate, or null if there's none
     */
    fun aggregate(key: String): S?

    /**
     * Finds a note an earlier save left.
     *
     * @param name the note's name
     * @return the note, or null if there's none
     */
    fun note(name: String): String?
}
