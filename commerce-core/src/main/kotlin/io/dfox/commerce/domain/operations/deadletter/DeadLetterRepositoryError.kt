package io.dfox.commerce.domain.operations.deadletter

/** Why a [DeadLetterRepository] couldn't save a dead letter's event */
sealed interface DeadLetterRepositoryError : DeadLetterError

/**
 * A new dead letter's ID was already taken.
 *
 * @property deadLetterId the ID
 */
data class DeadLetterAlreadyExists(val deadLetterId: DeadLetterId): DeadLetterRepositoryError

/**
 * An event was for a dead letter that doesn't exist.
 *
 * @property deadLetterId the dead letter's ID
 */
data class DeadLetterNotFound(val deadLetterId: DeadLetterId): DeadLetterRepositoryError

/**
 * Another change to the dead letter was saved first, so the event doesn't follow on from it.
 *
 * @property deadLetterId the dead letter's ID
 * @property currentVersion the version the dead letter is at now
 * @property sequenceNumber the event's sequence number, which doesn't follow [currentVersion]
 */
data class DeadLetterVersionConflict(
    val deadLetterId: DeadLetterId,
    val currentVersion: Int,
    val sequenceNumber: Int
): DeadLetterRepositoryError
