package io.dfox.commerce.domain.operations.deadletter

sealed interface DeadLetterRepositoryError : DeadLetterError

data class DeadLetterAlreadyExists(val deadLetterId: DeadLetterId): DeadLetterRepositoryError

data class DeadLetterNotFound(val deadLetterId: DeadLetterId): DeadLetterRepositoryError

/** Another change was saved first, so the dead letter is at [currentVersion], which an event numbered [sequenceNumber] doesn't follow */
data class DeadLetterVersionConflict(
    val deadLetterId: DeadLetterId,
    val currentVersion: Int,
    val sequenceNumber: Int
): DeadLetterRepositoryError
