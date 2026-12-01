package io.dfox.commerce.api

import io.dfox.commerce.api.FieldProblem.*
import io.dfox.commerce.validation.DuplicateKey as DomainDuplicateKey
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.InvalidUuid as DomainInvalidUuid
import io.dfox.commerce.validation.MalformedLanguageTag as DomainMalformedLanguageTag
import io.dfox.commerce.validation.MaxDecimalPlacesExceeded as DomainMaxDecimalPlacesExceeded
import io.dfox.commerce.validation.MaxLengthExceeded as DomainMaxLengthExceeded
import io.dfox.commerce.validation.MaxWholeDigitsExceeded as DomainMaxWholeDigitsExceeded
import io.dfox.commerce.validation.MissingKey as DomainMissingKey
import io.dfox.commerce.validation.Negative as DomainNegative
import io.dfox.commerce.validation.NoLanguage as DomainNoLanguage
import io.dfox.commerce.validation.PatternMismatch as DomainPatternMismatch
import io.dfox.commerce.validation.Required as DomainRequired
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.ValidationErrors

import java.util.Locale

/**
 * One thing wrong with a field of a request. The client owns the wording, so this holds only the
 * values needed to fill in the message.
 *
 * @property error a stable name for what's wrong
 */
sealed class FieldProblem(val error: String) {
    /** The field's path, such as `"translations.es.name"` */
    abstract val field: String

    /** A string was empty, or only spaces, where a value is required */
    data class Required(override val field: String): FieldProblem("REQUIRED")

    /**
     * A string was longer than it may be.
     *
     * @property expected the most characters it may have
     * @property actual how many it had
     */
    data class MaxLengthExceeded(
        override val field: String,
        val expected: Int,
        val actual: Int
    ): FieldProblem("MAX_LENGTH_EXCEEDED")

    /**
     * A string didn't match the pattern it must. The pattern itself stays on the server, since the
     * client explains it for each field.
     */
    data class PatternMismatch(override val field: String): FieldProblem("PATTERN_MISMATCH")

    /**
     * A number was below zero where it mustn't be.
     *
     * @property actual the number, as a decimal string
     */
    data class Negative(override val field: String, val actual: String): FieldProblem("NEGATIVE")

    /**
     * A number had more decimal places than it may.
     *
     * @property expected the most places it may have
     * @property actual how many it had, not counting trailing zeros
     */
    data class MaxDecimalPlacesExceeded(
        override val field: String,
        val expected: Int,
        val actual: Int
    ): FieldProblem("MAX_DECIMAL_PLACES_EXCEEDED")

    /**
     * A number had more digits before its decimal point than it may.
     *
     * @property expected the most digits it may have
     * @property actual how many it had
     */
    data class MaxWholeDigitsExceeded(
        override val field: String,
        val expected: Int,
        val actual: Int
    ): FieldProblem("MAX_WHOLE_DIGITS_EXCEEDED")

    /**
     * A map didn't have a key it must.
     *
     * @property expected the key that was missing
     */
    data class MissingKey(override val field: String, val expected: String): FieldProblem("MISSING_KEY")

    /**
     * A key appeared more than once where each must be different.
     *
     * @property actual the key that was repeated
     */
    data class DuplicateKey(override val field: String, val actual: String): FieldProblem("DUPLICATE_KEY")

    /**
     * A locale had no language, which text needs to be in.
     *
     * @property actual the locale's tag
     */
    data class NoLanguage(override val field: String, val actual: String): FieldProblem("NO_LANGUAGE")

    /**
     * A language tag wasn't well formed.
     *
     * @property tag the tag as it was given
     */
    data class MalformedLanguageTag(
        override val field: String,
        val tag: String
    ): FieldProblem("MALFORMED_LANGUAGE_TAG")

    /**
     * A string wasn't a UUID.
     *
     * @property actual the string
     */
    data class InvalidUuid(override val field: String, val actual: String): FieldProblem("INVALID_UUID")
}

/**
 * Maps validation errors for clients.
 *
 * @return each problem, under its field's path
 */
fun List<ValidationError>.toApi(): List<FieldProblem> = flatMap { error -> error.toApi(emptyList()) }

/** Each problem in the error, with [path] the fields that it's inside, outermost first */
private fun ValidationError.toApi(path: List<String>): List<FieldProblem> {
    val field = path.joinToString(".")
    return when (this) {
        is FieldInvalid -> error.toApi(path + this.field)
        is ValidationErrors -> errors.flatMap { error -> error.toApi(path) }
        is DomainMaxLengthExceeded -> listOf(MaxLengthExceeded(field, expected, actual))
        is DomainPatternMismatch -> listOf(PatternMismatch(field))
        is DomainNegative -> listOf(Negative(field, actual.toPlainString()))
        is DomainMaxDecimalPlacesExceeded -> listOf(MaxDecimalPlacesExceeded(field, expected, actual))
        is DomainMaxWholeDigitsExceeded -> listOf(MaxWholeDigitsExceeded(field, expected, actual))
        is DomainMissingKey<*> -> listOf(MissingKey(field, expected.toApiKey()))
        is DomainDuplicateKey<*> -> listOf(DuplicateKey(field, actual.toApiKey()))
        is DomainNoLanguage -> listOf(NoLanguage(field, actual.toLanguageTag()))
        is DomainMalformedLanguageTag -> listOf(MalformedLanguageTag(field, tag))
        is DomainRequired -> listOf(Required(field))
        is DomainInvalidUuid -> listOf(InvalidUuid(field, actual))
    }
}

/** A key as the API writes it, with a locale as its tag, such as es-MX, as everywhere else in the API */
private fun Any?.toApiKey(): String =
    if (this is Locale) toLanguageTag() else toString()
