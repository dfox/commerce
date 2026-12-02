package io.dfox.commerce.validation

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.mapError
import kotlin.reflect.KProperty

/**
 * A property that checks can be tagged with, such as `Product::sku.field`. Calling it with a check,
 * as in `Product::sku.field(Sku.of(sku))`, tags the check's error with the property's name.
 *
 * @property name the property's name, as the API reports it
 */
@JvmInline
value class Field<T> internal constructor(private val name: String) {

    /**
     * Says which property a check is about, by tagging its error with the property's name.
     *
     * @param result the check of the property's value, which must be of the property's own type
     * @return [result] unchanged if it passed, or its error inside a [FieldInvalid] naming the property
     */
    operator fun invoke(result: Result<T, ValidationError>): Result<T, ValidationError> =
        result.mapError { error -> FieldInvalid(name, error) }
}

/**
 * The property as a [Field], for tagging the check of its value. Prefer this to naming the field with
 * a string, since renaming the property can't break it.
 *
 * A function taking the property and the check together would let Kotlin widen their types to one
 * they share, so a check of the wrong type would still compile. Getting the [Field] first fixes its
 * type to the property's before the check is seen.
 */
val <T> KProperty<T>.field: Field<T>
    get() = Field(name)
