package io.dfox.commerce.domain.catalog.showcase

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.matches
import io.dfox.commerce.validation.maxLength

/**
 * What a showcase is found by, which no other showcase may share. It's in the showcase's URL, so
 * it's lowercase letters and digits, in words joined by hyphens. Only [of] can make one, so one
 * that exists is valid.
 *
 * @property value the name
 */
@JvmInline
value class ShowcaseName private constructor(val value: String) {
    /**
     * Writes the name as it goes in a URL.
     *
     * @return the name
     */
    override fun toString() = value

    /** Makes names from input, and holds the ones the shop uses */
    companion object {
        /** The most characters a name may have */
        const val MAX_LENGTH = 64
        private val FORMAT = Regex("[a-z0-9]+(-[a-z0-9]+)*")

        /** The shop's home page's showcase, the only one there is for now */
        val HOME = ShowcaseName("home")

        /**
         * Makes a name from input.
         *
         * @param value the name
         * @return the name, or the [ValidationError] saying why [value] isn't one
         */
        fun of(value: String): Result<ShowcaseName, ValidationError> =
            maxLength(value, MAX_LENGTH)
                .andThen { matches(value, FORMAT) }
                .map(::ShowcaseName)
    }
}
