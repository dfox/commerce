package io.dfox.commerce.domain.operations.deadletter

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.maxLength
import io.dfox.commerce.validation.required

/**
 * Why a person set a dead letter aside without replaying it, such as that the business was put
 * right by hand. Only [of] can make one.
 *
 * @property value the reason, as the person wrote it
 */
@JvmInline
value class DismissalReason private constructor(val value: String) {
    /**
     * Writes the reason as it's shown.
     *
     * @return the reason
     */
    override fun toString() = value

    /** Makes reasons from input */
    companion object {
        /** The most characters a reason may have */
        const val MAX_LENGTH = 500

        /**
         * Makes a reason from input.
         *
         * @param value the reason, which is trimmed
         * @return the reason, or the [ValidationError] saying why it isn't one, such as being empty
         */
        fun of(value: String): Result<DismissalReason, ValidationError> =
            required(value)
                .andThen { trimmed -> maxLength(trimmed, MAX_LENGTH) }
                .map(::DismissalReason)
    }
}
