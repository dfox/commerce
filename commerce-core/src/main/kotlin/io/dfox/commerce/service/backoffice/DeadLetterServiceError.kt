package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterError
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.validation.ValidationError

/** What the dead letter service can't do */
sealed interface DeadLetterServiceError : ServiceError {
    /**
     * The dead letter refused the change, or wasn't found, as the domain reports it.
     *
     * @property error why
     */
    data class DeadLetterRefused(val error: DeadLetterError): DeadLetterServiceError

    /**
     * The reason for dismissing one is missing or too long.
     *
     * @property error what's wrong, under its field
     */
    data class InvalidDismissalReason(val error: ValidationError): DeadLetterServiceError

    /**
     * Replaying it failed, so it's still waiting, with the reason recorded.
     *
     * @property deadLetter the dead letter, as it is now
     * @property reason why the replay failed
     */
    data class ReplayFailed(val deadLetter: DeadLetter, val reason: String): DeadLetterServiceError
}
