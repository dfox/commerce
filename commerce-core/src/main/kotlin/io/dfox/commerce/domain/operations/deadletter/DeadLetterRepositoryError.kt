package io.dfox.commerce.domain.operations.deadletter

sealed interface DeadLetterRepositoryError : DeadLetterError

data class DeadLetterAlreadyExists(val deadLetterId: DeadLetterId): DeadLetterRepositoryError

data class DeadLetterNotFound(val deadLetterId: DeadLetterId): DeadLetterRepositoryError

data class DeadLetterVersionConflict(
    val deadLetterId: DeadLetterId,
    val currentVersion: Int,
    val sequenceNumber: Int
): DeadLetterRepositoryError
