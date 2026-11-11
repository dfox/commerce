package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterError
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.validation.ValidationError

/** What the dead letter service can't do */
sealed interface DeadLetterServiceError : ServiceError {
    /** The dead letter refused the change, or wasn't found, as the domain reports it */
    data class DeadLetterRefused(val error: DeadLetterError): DeadLetterServiceError

    /** The reason for dismissing one is missing or too long, tagged with its field */
    data class InvalidDismissalReason(val error: ValidationError): DeadLetterServiceError

    /** Replaying it failed, for [reason], so [deadLetter] is still waiting, with that reason recorded */
    data class ReplayFailed(val deadLetter: DeadLetter, val reason: String): DeadLetterServiceError
}
