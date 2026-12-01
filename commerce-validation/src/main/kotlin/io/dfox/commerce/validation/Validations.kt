package io.dfox.commerce.validation

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapError
import java.math.BigDecimal
import java.util.Currency
import java.util.IllformedLocaleException
import java.util.Locale
import kotlin.reflect.KProperty
import kotlin.uuid.Uuid

/**
 * Says which field a check is about, by tagging its error with the field's name.
 *
 * @param field the field's name, as the API reports it
 * @param result the check of the field's value
 * @return [result] unchanged if it passed, or its error inside a [FieldInvalid] naming [field]
 */
fun <T> field(field: String, result: Result<T, ValidationError>): Result<T, ValidationError> =
    result.mapError { error -> FieldInvalid(field, error) }

/**
 * Says which property a check is about, by tagging its error with the property's name. Prefer this
 * to naming the field with a string, since renaming the property can't break it.
 *
 * @param property the property the value is for, such as `Product::sku`
 * @param result the check of the property's value
 * @return [result] unchanged if it passed, or its error inside a [FieldInvalid] naming [property]
 */
fun <T> field(property: KProperty<T>, result: Result<T, ValidationError>): Result<T, ValidationError> =
    result.mapError { error -> FieldInvalid(property.name, error) }

/**
 * A string was longer than it may be.
 *
 * @property expected the most characters it may have
 * @property actual how many it had
 */
data class MaxLengthExceeded(
    val expected: Int,
    val actual: Int
): ValidationError

/**
 * Checks that a string is no longer than a limit.
 *
 * @param string the text to check
 * @param length the most characters it may have
 * @return [string] unchanged, or [MaxLengthExceeded] if it's longer
 */
fun maxLength(string: String, length: Int): Result<String, MaxLengthExceeded> =
    if (string.length > length) {
        Err(MaxLengthExceeded(length, string.length))
    }
    else {
        Ok(string)
    }

/** A string was empty, or only spaces, where a value is required */
data object Required : ValidationError

/**
 * Checks that a string has something in it other than spaces.
 *
 * @param string the text to check
 * @return [string] with the spaces at either end removed, or [Required] if nothing is left
 */
fun required(string: String): Result<String, Required> =
    string.trim().let { trimmed ->
        if (trimmed.isEmpty()) {
            Err(Required)
        }
        else {
            Ok(trimmed)
        }
    }

/**
 * A string didn't match the pattern it must.
 *
 * @property expected the pattern, as a regular expression
 * @property actual the string that didn't match it
 */
data class PatternMismatch(
    val expected: String,
    val actual: String
): ValidationError

/**
 * Checks that the whole of a string matches a pattern.
 *
 * @param string the text to check
 * @param pattern the regular expression it must match from start to end
 * @return [string] unchanged, or [PatternMismatch] if it doesn't match
 */
fun matches(string: String, pattern: Regex): Result<String, PatternMismatch> =
    if (!pattern.matches(string)) {
        Err(PatternMismatch(pattern.pattern, string))
    }
    else {
        Ok(string)
    }

/**
 * A number was below zero where it mustn't be.
 *
 * @property actual the number
 */
data class Negative(
    val actual: BigDecimal
): ValidationError

/**
 * Checks that a number isn't below zero.
 *
 * @param number the number to check
 * @return [number] unchanged, or [Negative] if it's below zero
 */
fun notNegative(number: BigDecimal): Result<BigDecimal, Negative> =
    if (number.signum() < 0) {
        Err(Negative(number))
    }
    else {
        Ok(number)
    }

/**
 * A number had more decimal places than it may.
 *
 * @property expected the most places it may have
 * @property actual how many it had, not counting trailing zeros
 */
data class MaxDecimalPlacesExceeded(
    val expected: Int,
    val actual: Int
): ValidationError

/**
 * Checks that a number has no more than a given number of decimal places. Trailing zeros don't
 * count, so `19.990` has two.
 *
 * @param number the number to check
 * @param places the most decimal places it may have
 * @return [number] unchanged, or [MaxDecimalPlacesExceeded] if it has more
 */
fun maxDecimalPlaces(number: BigDecimal, places: Int): Result<BigDecimal, MaxDecimalPlacesExceeded> {
    val actual = number.stripTrailingZeros().scale()
    return if (actual > places) {
        Err(MaxDecimalPlacesExceeded(places, actual))
    }
    else {
        Ok(number)
    }
}

/**
 * A number had more digits before its decimal point than it may.
 *
 * @property expected the most digits it may have
 * @property actual how many it had
 */
data class MaxWholeDigitsExceeded(
    val expected: Int,
    val actual: Int
): ValidationError

/**
 * Checks that a number has no more than a given number of digits before its decimal point. An
 * exponent counts, so `1E+3` has four.
 *
 * @param number the number to check
 * @param digits the most digits it may have before the decimal point
 * @return [number] unchanged, or [MaxWholeDigitsExceeded] if it has more
 */
fun maxWholeDigits(number: BigDecimal, digits: Int): Result<BigDecimal, MaxWholeDigitsExceeded> {
    val actual = number.precision() - number.scale()
    return if (actual > digits) {
        Err(MaxWholeDigitsExceeded(digits, actual))
    }
    else {
        Ok(number)
    }
}

/**
 * At most this many digits before the decimal point in an amount of money. This isn't a limit on
 * prices: it stops a tiny input such as `1e1000000000` from taking a huge amount of memory to make
 * exact.
 */
private const val MAX_MONEY_WHOLE_DIGITS = 30

/**
 * Checks that an amount is a valid amount of money in a currency: not negative, and with no more
 * decimal places than the currency has, such as two for dollars.
 *
 * @param amount the amount to check
 * @param currency the currency it's in, which sets how many decimal places it may have
 * @return [amount] held to exactly the currency's places, so `19.9` becomes `19.90`, or the
 * [ValidationError] for the first check it fails
 */
fun money(amount: BigDecimal, currency: Currency): Result<BigDecimal, ValidationError> =
    notNegative(amount)
        .andThen { maxWholeDigits(amount, MAX_MONEY_WHOLE_DIGITS) }
        .andThen { maxDecimalPlaces(amount, currency.defaultFractionDigits) }
        .map { validAmount -> validAmount.setScale(currency.defaultFractionDigits) }

/**
 * A map didn't have a key it must.
 *
 * @property expected the key that was missing
 */
data class MissingKey<K>(
    val expected: K
): ValidationError

/**
 * Checks that a map has a given key, such as the default language among a product's translations.
 *
 * @param map the map to check
 * @param key the key it must have
 * @return [map] unchanged, or [MissingKey] if it doesn't have [key]
 */
fun <K, V> containsKey(map: Map<K, V>, key: K): Result<Map<K, V>, MissingKey<K>> =
    if (key !in map) {
        Err(MissingKey(key))
    }
    else {
        Ok(map)
    }

/**
 * A key appeared more than once where each must be different.
 *
 * @property actual the key that was repeated
 */
data class DuplicateKey<K>(
    val actual: K
): ValidationError

/**
 * Checks that a key appears only once among keys that can repeat one, such as two language tags
 * that read as the same locale.
 *
 * @param key the key to check
 * @param keys every key, including [key]
 * @return [key] unchanged, or [DuplicateKey] if it appears in [keys] more than once
 */
fun <K> uniqueKey(key: K, keys: Collection<K>): Result<K, DuplicateKey<K>> =
    if (keys.count { it == key } > 1) {
        Err(DuplicateKey(key))
    }
    else {
        Ok(key)
    }

/**
 * A locale had no language, which text needs to be in.
 *
 * @property actual the locale
 */
data class NoLanguage(
    val actual: Locale
): ValidationError

/**
 * Checks that a locale has a language. [Locale.ROOT], which the tag `und` reads as, has none.
 *
 * @param locale the locale to check
 * @return [locale] unchanged, or [NoLanguage] if it has no language
 */
fun hasLanguage(locale: Locale): Result<Locale, NoLanguage> =
    if (locale.language.isEmpty()) {
        Err(NoLanguage(locale))
    }
    else {
        Ok(locale)
    }

/**
 * A language tag wasn't well formed.
 *
 * @property tag the tag as it was given
 */
data class MalformedLanguageTag(
    val tag: String
): ValidationError

/**
 * Reads a language tag, such as `es-MX`, strictly. `Locale.forLanguageTag` would quietly drop
 * whatever it can't read, turning `es-MX-!!` into `es-MX`, so this refuses a tag that isn't well
 * formed instead. Extensions such as a calendar are dropped, because text depends only on the
 * language and region.
 *
 * @param tag the tag to read
 * @return the locale [tag] names, or [MalformedLanguageTag] if it isn't well formed
 */
fun languageTag(tag: String): Result<Locale, ValidationError> =
    try {
        Ok(Locale.Builder().setLanguageTag(tag).build().stripExtensions())
    }
    catch (_: IllformedLocaleException) {
        Err(MalformedLanguageTag(tag))
    }

/**
 * A string wasn't a UUID.
 *
 * @property actual the string
 */
data class InvalidUuid(
    val actual: String
): ValidationError

/**
 * Reads a UUID, such as an ID in a URL.
 *
 * @param string the text to read
 * @return the UUID [string] holds, or [InvalidUuid] if it isn't one
 */
fun uuid(string: String): Result<Uuid, InvalidUuid> =
    Uuid.parseOrNull(string)?.let { Ok(it) } ?: Err(InvalidUuid(string))
