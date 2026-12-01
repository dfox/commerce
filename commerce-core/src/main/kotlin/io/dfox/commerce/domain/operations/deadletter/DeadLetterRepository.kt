package io.dfox.commerce.domain.operations.deadletter

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page

/** Where dead letters are saved, as their events, and found again */
interface DeadLetterRepository {
    /**
     * Chooses an ID for a new dead letter. The repository chooses it, so that it can keep a
     * subscription's dead letters together, which is how it counts those waiting.
     *
     * @param subscription the subscription that gave up on the record
     * @return the ID
     */
    fun newId(subscription: String): DeadLetterId

    /**
     * Finds a dead letter as it is now.
     *
     * @param id the dead letter's ID
     * @return the dead letter, or null if there's no such dead letter
     */
    suspend fun findDeadLetter(id: DeadLetterId): DeadLetter?

    /**
     * Finds a page of the dead letters that are waiting, oldest first.
     *
     * @param subscription the subscription to find them for, or null for every subscription
     * @param after the place to start after, or null to start with the oldest
     * @param size the most dead letters the page holds
     * @return a page of waiting dead letters, with where the next page starts
     */
    suspend fun findWaiting(subscription: String? = null, after: DeadLetterCursor?, size: Int): Page<DeadLetter, DeadLetterCursor>

    /**
     * Finds the oldest dead letter waiting from a subscription with a key. Records with the same
     * key are handled in order, so it's also the first of them in the log.
     *
     * @param subscription the subscription
     * @param key the records' key
     * @return the dead letter, or null if none is waiting
     */
    suspend fun findOldestWaiting(subscription: String, key: String): DeadLetter?

    /**
     * Counts the dead letters waiting from each subscription.
     *
     * @return how many are waiting from each, leaving out a subscription with none
     */
    suspend fun countWaiting(): Map<String, Int>

    /**
     * Saves an event, if the dead letter is still at the version its command was handled on.
     *
     * @param event the event to save
     * @return nothing if it's saved, or a [DeadLetterRepositoryError] saying why it wasn't
     */
    suspend fun save(event: DeadLetterEvent): Result<Unit, DeadLetterRepositoryError>
}
