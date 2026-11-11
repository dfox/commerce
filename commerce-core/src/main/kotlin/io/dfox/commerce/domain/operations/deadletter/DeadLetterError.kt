package io.dfox.commerce.domain.operations.deadletter

import io.dfox.commerce.domain.DomainError

sealed interface DeadLetterError : DomainError

/** It has already been replayed or dismissed */
data class DeadLetterClosed(val status: DeadLetterStatus): DeadLetterError

/**
 * [earlier] is waiting, from the same subscription and with the same key, so it has to be dealt
 * with first, or the records would be handled out of order
 */
data class EarlierDeadLetterWaiting(val earlier: DeadLetterId): DeadLetterError
