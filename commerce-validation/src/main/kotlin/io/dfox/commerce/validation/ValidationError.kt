package io.dfox.commerce.validation

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.mapError

/** What a validation function in this package found wrong */
sealed interface ValidationError

/**
 * Says which field an error is about. A field inside another is tagged at each level, so
 * `FieldInvalid("translations", FieldInvalid("es", FieldInvalid("name", Required)))` is the Spanish
 * name.
 *
 * @property field the field's name
 * @property error what was wrong with it
 */
data class FieldInvalid(
    val field: String,
    val error: ValidationError
): ValidationError

/**
 * Several errors from one check, such as a field with fields of its own, as one error, so that the
 * check can be collected with others. `collect` reports each of them on its own, so this never
 * reaches a result.
 *
 * @property errors each error the check found
 */
data class ValidationErrors(
    val errors: List<ValidationError>
): ValidationError

/**
 * Says which field a check is about, by tagging its error with the field's name.
 *
 * @param field the field's name
 * @return this result unchanged if it passed, or its error inside a [FieldInvalid] naming [field]
 */
fun <T> Result<T, ValidationError>.forField(field: String): Result<T, FieldInvalid> =
    mapError { error -> FieldInvalid(field, error) }

/**
 * Says which field several errors are about, by tagging each with the field's name, and makes them
 * one error, so that they can be collected with other checks.
 *
 * @param field the field's name
 * @return this result unchanged if it passed, or its errors, each inside a [FieldInvalid] naming
 * [field], as one [ValidationErrors]
 */
// Result is an inline class, so without this both forField functions would have the same JVM signature
@JvmName("forFieldEach")
fun <T> Result<T, List<ValidationError>>.forField(field: String): Result<T, ValidationErrors> =
    mapError { errors -> ValidationErrors(errors.map { error -> FieldInvalid(field, error) }) }

/**
 * Makes several errors one, so that they can be collected with other checks.
 *
 * @return this result unchanged if it passed, or its errors as one [ValidationErrors]
 */
fun <T> Result<T, List<ValidationError>>.asOneError(): Result<T, ValidationErrors> =
    mapError { errors -> ValidationErrors(errors) }
