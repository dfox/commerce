package io.dfox.commerce.domain.operations.deadletter

import io.dfox.commerce.domain.DomainError

/** Why a dead letter refused a change */
sealed interface DeadLetterError : DomainError

/**
 * It has already been replayed or dismissed.
 *
 * @property status what happened to it
 */
data class DeadLetterClosed(val status: DeadLetterStatus): DeadLetterError

/**
 * An earlier dead letter is waiting, from the same subscription and with the same key, so it has
 * to be dealt with first, or the records would be handled out of order.
 *
 * @property earlier the earlier dead letter
 */
data class EarlierDeadLetterWaiting(val earlier: DeadLetterId): DeadLetterError
