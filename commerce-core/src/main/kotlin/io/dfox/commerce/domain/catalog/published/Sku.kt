package io.dfox.commerce.domain.catalog.published

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.matches
import io.dfox.commerce.validation.maxLength

/**
 * A product's stock-keeping unit, which only [of] can make, so one that exists is valid. SKUs
 * sort by their characters' codes, so the order is the same in every language.
 */
@JvmInline
value class Sku private constructor(val value: String) : Comparable<Sku> {
    override fun toString() = value

    override fun compareTo(other: Sku): Int = value.compareTo(other.value)

    companion object {
        const val MAX_LENGTH = 64
        private val FORMAT = Regex("\\S+")

        fun of(value: String): Result<Sku, ValidationError> =
            maxLength(value, MAX_LENGTH)
                .andThen { matches(value, FORMAT) }
                .map(::Sku)
    }
}
