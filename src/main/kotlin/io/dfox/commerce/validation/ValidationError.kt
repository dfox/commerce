package io.dfox.commerce.validation

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.mapError

/** What a validation function in this package found wrong */
sealed interface ValidationError

/**
 * Says which field [error] is about. A field inside another is tagged at each level, so
 * `FieldInvalid("translations", FieldInvalid("es", FieldInvalid("name", Required)))` is the Spanish
 * name.
 */
data class FieldInvalid(
    val field: String,
    val error: ValidationError
): ValidationError

/**
 * Several errors from one check, such as a field with fields of its own, so that the check can be
 * collected with others. `collect` reports each of them on its own, so this never reaches a result.
 */
data class ValidationErrors(
    val errors: List<ValidationError>
): ValidationError

fun <T> Result<T, ValidationError>.forField(field: String): Result<T, FieldInvalid> =
    mapError { error -> FieldInvalid(field, error) }

/** Tags each of the errors with [field], as one error so that it can be collected */
// Result is an inline class, so without this both forField functions would have the same JVM signature
@JvmName("forFieldEach")
fun <T> Result<T, List<ValidationError>>.forField(field: String): Result<T, ValidationErrors> =
    mapError { errors -> ValidationErrors(errors.map { error -> FieldInvalid(field, error) }) }

/** The errors as one, so that they can be collected with other checks */
fun <T> Result<T, List<ValidationError>>.asOneError(): Result<T, ValidationErrors> =
    mapError { errors -> ValidationErrors(errors) }
