package io.dfox.commerce.domain.catalog.attribute

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.maxLength
import io.dfox.commerce.validation.required

/**
 * What a product has for an attribute, such as Blue for Color. Values are typed on each product
 * and aren't translated. They're kept trimmed and otherwise compared exactly, so "Blue" and "blue"
 * are two values.
 *
 * @property value the value as it's shown
 */
@JvmInline
value class AttributeValue private constructor(val value: String) {
    /**
     * Writes the value as it's shown.
     *
     * @return the value
     */
    override fun toString() = value

    /** Makes values from input */
    companion object {
        /** The most characters a value may have */
        const val MAX_LENGTH = 100

        /**
         * Makes a value from input.
         *
         * @param value the value, which is trimmed
         * @return the value, or the [ValidationError] saying why it isn't one, such as being empty
         */
        fun of(value: String): Result<AttributeValue, ValidationError> =
            required(value)
                .andThen { trimmed -> maxLength(trimmed, MAX_LENGTH) }
                .map(::AttributeValue)
    }
}
