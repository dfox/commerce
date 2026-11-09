package io.dfox.commerce.domain.catalog.published

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.matches
import io.dfox.commerce.validation.maxLength

/** A product's stock-keeping unit, which only [of] can make, so one that exists is valid */
@JvmInline
value class Sku private constructor(val value: String) {
    override fun toString() = value

    companion object {
        const val MAX_LENGTH = 64
        private val FORMAT = Regex("\\S+")

        fun of(value: String): Result<Sku, ValidationError> =
            maxLength(value, MAX_LENGTH)
                .andThen { matches(value, FORMAT) }
                .map(::Sku)
    }
}
