package io.dfox.commerce.domain.catalog.published

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.matches
import io.dfox.commerce.validation.maxLength

/**
 * A product's stock-keeping unit, the code the shop knows it by, which no other product may share.
 * Only [of] can make one, so one that exists is valid.
 *
 * @property value the code
 */
@JvmInline
value class Sku private constructor(val value: String) : Comparable<Sku> {
    /**
     * Writes the SKU as it's shown.
     *
     * @return the code
     */
    override fun toString() = value

    /**
     * Compares two SKUs by their characters' codes, so the order is the same in every language.
     *
     * @param other the other SKU
     * @return less than zero if this comes first, more than zero if [other] does, or zero for the
     * same SKU
     */
    override fun compareTo(other: Sku): Int = value.compareTo(other.value)

    /** Makes SKUs from input, and says how long one may be */
    companion object {
        /** The most characters a SKU may have */
        const val MAX_LENGTH = 64
        private val FORMAT = Regex("\\S+")

        /**
         * Makes a SKU from input.
         *
         * @param value the code, which must have no spaces
         * @return the SKU, or the [ValidationError] saying why [value] isn't one
         */
        fun of(value: String): Result<Sku, ValidationError> =
            maxLength(value, MAX_LENGTH)
                .andThen { matches(value, FORMAT) }
                .map(::Sku)
    }
}
