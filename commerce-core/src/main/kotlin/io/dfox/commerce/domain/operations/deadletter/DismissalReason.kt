package io.dfox.commerce.domain.operations.deadletter

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.maxLength
import io.dfox.commerce.validation.required

/** Why a person set a dead letter aside without replaying it, which only [of] can make */
@JvmInline
value class DismissalReason private constructor(val value: String) {
    override fun toString() = value

    companion object {
        const val MAX_LENGTH = 500

        fun of(value: String): Result<DismissalReason, ValidationError> =
            required(value)
                .andThen { trimmed -> maxLength(trimmed, MAX_LENGTH) }
                .map(::DismissalReason)
    }
}
