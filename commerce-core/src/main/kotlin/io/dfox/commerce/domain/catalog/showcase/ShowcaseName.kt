package io.dfox.commerce.domain.catalog.showcase

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.matches
import io.dfox.commerce.validation.maxLength

/**
 * What a showcase is found by, which only [of] can make, so one that exists is valid. It's in
 * the showcase's URL, so it's lowercase letters and digits, in words joined by hyphens.
 */
@JvmInline
value class ShowcaseName private constructor(val value: String) {
    override fun toString() = value

    companion object {
        const val MAX_LENGTH = 64
        private val FORMAT = Regex("[a-z0-9]+(-[a-z0-9]+)*")

        /** The shop's home page's showcase, the only one there is for now */
        val HOME = ShowcaseName("home")

        fun of(value: String): Result<ShowcaseName, ValidationError> =
            maxLength(value, MAX_LENGTH)
                .andThen { matches(value, FORMAT) }
                .map(::ShowcaseName)
    }
}
