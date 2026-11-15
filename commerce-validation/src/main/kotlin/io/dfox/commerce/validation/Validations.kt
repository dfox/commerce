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

fun <T> field(field: String, result: Result<T, ValidationError>): Result<T, ValidationError> =
    result.mapError { error -> FieldInvalid(field, error) }

fun <T> field(property: KProperty<T>, result: Result<T, ValidationError>): Result<T, ValidationError> =
    result.mapError { error -> FieldInvalid(property.name, error) }

data class MaxLengthExceeded(
    val expected: Int,
    val actual: Int
): ValidationError

fun maxLength(string: String, length: Int): Result<String, MaxLengthExceeded> =
    if (string.length > length) {
        Err(MaxLengthExceeded(length, string.length))
    }
    else {
        Ok(string)
    }

data object Required : ValidationError

fun required(string: String): Result<String, Required> =
    string.trim().let { trimmed ->
        if (trimmed.isEmpty()) {
            Err(Required)
        }
        else {
            Ok(trimmed)
        }
    }

data class PatternMismatch(
    val expected: String,
    val actual: String
): ValidationError

fun matches(string: String, pattern: Regex): Result<String, PatternMismatch> =
    if (!pattern.matches(string)) {
        Err(PatternMismatch(pattern.pattern, string))
    }
    else {
        Ok(string)
    }

data class Negative(
    val actual: BigDecimal
): ValidationError

fun notNegative(number: BigDecimal): Result<BigDecimal, Negative> =
    if (number.signum() < 0) {
        Err(Negative(number))
    }
    else {
        Ok(number)
    }

data class MaxDecimalPlacesExceeded(
    val expected: Int,
    val actual: Int
): ValidationError

/** Trailing zeros don't count, so `19.990` has two decimal places */
fun maxDecimalPlaces(number: BigDecimal, places: Int): Result<BigDecimal, MaxDecimalPlacesExceeded> {
    val actual = number.stripTrailingZeros().scale()
    return if (actual > places) {
        Err(MaxDecimalPlacesExceeded(places, actual))
    }
    else {
        Ok(number)
    }
}

data class MaxWholeDigitsExceeded(
    val expected: Int,
    val actual: Int
): ValidationError

/** The digits before the decimal point, so `1E+3` has four */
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
 * An amount of [currency] that isn't negative and has no more decimal places than the currency
 * has, such as two for dollars. It's returned held to exactly the currency's places, so `19.9`
 * becomes `19.90`.
 */
fun money(amount: BigDecimal, currency: Currency): Result<BigDecimal, ValidationError> =
    notNegative(amount)
        .andThen { maxWholeDigits(amount, MAX_MONEY_WHOLE_DIGITS) }
        .andThen { maxDecimalPlaces(amount, currency.defaultFractionDigits) }
        .map { validAmount -> validAmount.setScale(currency.defaultFractionDigits) }

data class MissingKey<K>(
    val expected: K
): ValidationError

fun <K, V> containsKey(map: Map<K, V>, key: K): Result<Map<K, V>, MissingKey<K>> =
    if (key !in map) {
        Err(MissingKey(key))
    }
    else {
        Ok(map)
    }

data class DuplicateKey<K>(
    val actual: K
): ValidationError

/** [key] appears only once in [keys], which can repeat one, such as two tags read as the same locale */
fun <K> uniqueKey(key: K, keys: Collection<K>): Result<K, DuplicateKey<K>> =
    if (keys.count { it == key } > 1) {
        Err(DuplicateKey(key))
    }
    else {
        Ok(key)
    }

data class NoLanguage(
    val actual: Locale
): ValidationError

/** [Locale.ROOT], which `und` reads as, is the locale with no language */
fun hasLanguage(locale: Locale): Result<Locale, NoLanguage> =
    if (locale.language.isEmpty()) {
        Err(NoLanguage(locale))
    }
    else {
        Ok(locale)
    }

data class MalformedLanguageTag(
    val tag: String
): ValidationError

/**
 * Reads [tag] strictly. Locale.forLanguageTag would quietly drop whatever it can't read, turning
 * `es-MX-!!` into `es-MX`, so this rejects a tag that isn't well formed instead. Extensions such as
 * a calendar are dropped, because text depends only on the language and region.
 */
fun languageTag(tag: String): Result<Locale, ValidationError> =
    try {
        Ok(Locale.Builder().setLanguageTag(tag).build().stripExtensions())
    }
    catch (_: IllformedLocaleException) {
        Err(MalformedLanguageTag(tag))
    }

data class InvalidUuid(
    val actual: String
): ValidationError

fun uuid(string: String): Result<Uuid, InvalidUuid> =
    Uuid.parseOrNull(string)?.let { Ok(it) } ?: Err(InvalidUuid(string))
