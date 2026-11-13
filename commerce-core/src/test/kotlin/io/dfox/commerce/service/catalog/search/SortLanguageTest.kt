package io.dfox.commerce.service.catalog.search

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.ProductText
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class SortLanguageTest {

    @Test
    fun testPicksTheReadersLanguageWithARegionFallingBackToItsLanguage() {
        assertEquals(SortLanguage.SPANISH, SortLanguage.of(Locale.LanguageRange.parse("es")))
        assertEquals(SortLanguage.SPANISH, SortLanguage.of(Locale.LanguageRange.parse("es-AR")))
        assertEquals(SortLanguage.SPANISH, SortLanguage.of(Locale.LanguageRange.parse("fr;q=0.9, es;q=0.8")))
    }

    @Test
    fun testALanguageTheShopIsNotWrittenInOrNoneGetsEnglish() {
        assertEquals(SortLanguage.ENGLISH, SortLanguage.of(Locale.LanguageRange.parse("fr")))
        assertEquals(SortLanguage.ENGLISH, SortLanguage.of(emptyList()))
    }

    @Test
    fun testANameInTheLanguageIsUsedOrElseTheDefaultLanguagesName() {
        val english = ProductText.of("Desk lamp", "A lamp").unwrap()
        val spanish = ProductText.of("Lámpara de escritorio", "Una lámpara").unwrap()
        val both = ProductTranslations.of(mapOf(Locale.ENGLISH to english, Locale.forLanguageTag("es") to spanish)).unwrap()
        val englishOnly = ProductTranslations.of(mapOf(Locale.ENGLISH to english)).unwrap()

        assertEquals("Lámpara de escritorio", SortLanguage.SPANISH.nameIn(both))
        assertEquals("Desk lamp", SortLanguage.ENGLISH.nameIn(both))
        assertEquals("Desk lamp", SortLanguage.SPANISH.nameIn(englishOnly))
    }
}
