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
 * One thing wrong with a field of a request. [field] is a path such as `"translations.es.name"`,
 * and [error] is a stable code. The client owns the wording, so this holds only the values needed
 * to fill in the message.
 */
sealed class FieldProblem(val error: String) {
    abstract val field: String

    data class Required(override val field: String): FieldProblem("REQUIRED")

    data class MaxLengthExceeded(
        override val field: String,
        val expected: Int,
        val actual: Int
    ): FieldProblem("MAX_LENGTH_EXCEEDED")

    /** The pattern itself stays on the server, since the client explains it for each field */
    data class PatternMismatch(override val field: String): FieldProblem("PATTERN_MISMATCH")

    data class Negative(override val field: String, val actual: String): FieldProblem("NEGATIVE")

    data class MaxDecimalPlacesExceeded(
        override val field: String,
        val expected: Int,
        val actual: Int
    ): FieldProblem("MAX_DECIMAL_PLACES_EXCEEDED")

    data class MaxWholeDigitsExceeded(
        override val field: String,
        val expected: Int,
        val actual: Int
    ): FieldProblem("MAX_WHOLE_DIGITS_EXCEEDED")

    data class MissingKey(override val field: String, val expected: String): FieldProblem("MISSING_KEY")

    data class DuplicateKey(override val field: String, val actual: String): FieldProblem("DUPLICATE_KEY")

    data class NoLanguage(override val field: String, val actual: String): FieldProblem("NO_LANGUAGE")

    data class MalformedLanguageTag(
        override val field: String,
        val tag: String
    ): FieldProblem("MALFORMED_LANGUAGE_TAG")

    data class InvalidUuid(override val field: String, val actual: String): FieldProblem("INVALID_UUID")
}

fun List<ValidationError>.toApi(): List<FieldProblem> = flatMap { error -> error.toApi(emptyList()) }

/** [path] is the fields that this error is inside, outermost first */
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

// A locale is written as its tag, such as es-MX, as everywhere else in the API
private fun Any?.toApiKey(): String =
    if (this is Locale) toLanguageTag() else toString()
