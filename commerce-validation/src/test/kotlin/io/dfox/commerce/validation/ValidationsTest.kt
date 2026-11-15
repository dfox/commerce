package io.dfox.commerce.validation

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import java.math.BigDecimal
import java.util.Currency
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class ValidationsTest {

    @Test
    fun testMaxLength() {
        assertEquals("abc", maxLength("abc", 3).unwrap())
        assertEquals(MaxLengthExceeded(3, 4), maxLength("abcd", 3).getError())
    }

    @Test
    fun testRequiredTrims() {
        assertEquals("a", required(" a ").unwrap())
        listOf("", " ", "\t\n").forEach { assertEquals(Required, required(it).getError(), it) }
    }

    @Test
    fun testUniqueKey() {
        val keys = listOf("en", "es", "es")

        assertEquals("en", uniqueKey("en", keys).unwrap())
        assertEquals(DuplicateKey("es"), uniqueKey("es", keys).getError())
    }

    @Test
    fun testMatches() {
        val pattern = Regex("\\S+")

        assertEquals("SKU-1", matches("SKU-1", pattern).unwrap())
        assertEquals(PatternMismatch("\\S+", "has space"), matches("has space", pattern).getError())
    }

    @Test
    fun testNotNegative() {
        assertEquals(BigDecimal.ZERO, notNegative(BigDecimal.ZERO).unwrap())
        assertEquals(Negative(BigDecimal("-0.01")), notNegative(BigDecimal("-0.01")).getError())
    }

    @Test
    fun testMaxDecimalPlaces() {
        assertEquals(BigDecimal("19.990"), maxDecimalPlaces(BigDecimal("19.990"), 2).unwrap())
        assertEquals(BigDecimal("1E+3"), maxDecimalPlaces(BigDecimal("1E+3"), 0).unwrap())
        assertEquals(MaxDecimalPlacesExceeded(2, 3), maxDecimalPlaces(BigDecimal("19.999"), 2).getError())
    }

    @Test
    fun testMaxWholeDigits() {
        assertEquals(BigDecimal("999.99"), maxWholeDigits(BigDecimal("999.99"), 3).unwrap())
        assertEquals(MaxWholeDigitsExceeded(3, 4), maxWholeDigits(BigDecimal("1E+3"), 3).getError())
        assertEquals(MaxWholeDigitsExceeded(30, 1_000_000_001), maxWholeDigits(BigDecimal("1E+1000000000"), 30).getError())
    }

    @Test
    fun testMoneyIsHeldToTheCurrencysDecimalPlaces() {
        val usd = Currency.getInstance("USD")

        assertEquals(BigDecimal("19.90"), money(BigDecimal("19.9"), usd).unwrap())
        assertEquals(BigDecimal("1000.00"), money(BigDecimal("1E+3"), usd).unwrap())
        assertEquals(Negative(BigDecimal("-0.01")), money(BigDecimal("-0.01"), usd).getError())
        assertEquals(MaxDecimalPlacesExceeded(2, 3), money(BigDecimal("19.999"), usd).getError())
        assertEquals(MaxWholeDigitsExceeded(30, 31), money(BigDecimal("1E+30"), usd).getError())
    }

    @Test
    fun testContainsKey() {
        val map = mapOf("en" to 1)

        assertEquals(map, containsKey(map, "en").unwrap())
        assertEquals(MissingKey("es"), containsKey(map, "es").getError())
    }

    @Test
    fun testHasLanguage() {
        assertEquals(Locale.ENGLISH, hasLanguage(Locale.ENGLISH).unwrap())
        assertEquals(NoLanguage(Locale.ROOT), hasLanguage(Locale.ROOT).getError())
        assertEquals(NoLanguage(Locale.ROOT), hasLanguage(Locale.forLanguageTag("und")).getError())
    }

    @Test
    fun testLanguageTagReadsWellFormedTags() {
        assertEquals(Locale.forLanguageTag("es-MX"), languageTag("es-MX").unwrap())
        assertEquals(Locale.forLanguageTag("es-MX"), languageTag("ES-mx").unwrap())
        assertEquals(Locale.forLanguageTag("zh-Hant"), languageTag("zh-Hant").unwrap())
    }

    @Test
    fun testLanguageTagDropsExtensions() {
        assertEquals(Locale.forLanguageTag("en-US"), languageTag("en-US-u-ca-buddhist").unwrap())
    }

    @Test
    fun testLanguageTagRejectsWhatIsNotWellFormed() {
        listOf("", "x", "*", "en_US", "not a language", "es-MX-!!").forEach { tag ->
            assertEquals(MalformedLanguageTag(tag), languageTag(tag).getError(), tag)
        }
    }

    @Test
    fun testUuid() {
        assertEquals(Uuid.parse("9044d7c4-7bea-4370-b9a5-cb6461b67ca2"), uuid("9044d7c4-7bea-4370-b9a5-cb6461b67ca2").unwrap())
        listOf("", "not a uuid", "9044d7c4-7bea-4370-b9a5", "9044d7c4-7bea-4370-b9a5-cb6461b67ca2x").forEach {
            assertEquals(InvalidUuid(it), uuid(it).getError(), it)
        }
    }

    @Test
    fun testLanguageTagLeavesALanguagelessTagToTheProduct() {
        assertEquals(Locale.ROOT, languageTag("und").unwrap())
    }
}
