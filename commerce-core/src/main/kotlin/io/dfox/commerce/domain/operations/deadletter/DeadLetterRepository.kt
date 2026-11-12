package io.dfox.commerce.domain.operations.deadletter

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page

interface DeadLetterRepository {
    /**
     * An ID for a new dead letter from [subscription]. The repository chooses it, so that it can
     * keep a subscription's dead letters together, which is how it counts those waiting.
     */
    fun newId(subscription: String): DeadLetterId

    suspend fun findDeadLetter(id: DeadLetterId): DeadLetter?

    /**
     * Up to [size] dead letters that are waiting, oldest first, starting after [after], or with
     * the oldest if it's null. With a [subscription], only that subscription's.
     */
    suspend fun findWaiting(subscription: String? = null, after: DeadLetterCursor?, size: Int): Page<DeadLetter, DeadLetterCursor>

    /**
     * The oldest dead letter waiting from [subscription] with [key], or null if none is. Records
     * with the same key are handled in order, so it's also the first of them in the log.
     */
    suspend fun findOldestWaiting(subscription: String, key: String): DeadLetter?

    /** How many are waiting from each subscription. One with none waiting isn't there. */
    suspend fun countWaiting(): Map<String, Int>

    /** Saves [event] if the dead letter is still at the version its command was handled on */
    suspend fun save(event: DeadLetterEvent): Result<Unit, DeadLetterRepositoryError>
}
