package io.dfox.commerce.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProductTranslationsTest {

    private val english = ProductText("Lamp", "A lamp")
    private val spanish = ProductText("Lámpara", "Una lámpara")
    private val mexican = ProductText("Lamparita", "Una lamparita")
    private val translations = ProductTranslations(
        mapOf(
            Language.DEFAULT to english,
            Language.of("es") to spanish,
            Language.of("es-MX") to mexican
        )
    )

    private fun textFor(vararg tags: String) = translations.textFor(tags.map { Language.of(it) })

    @Test
    fun testFindsTheExactLanguage() {
        assertEquals(spanish, textFor("es"))
        assertEquals(mexican, textFor("es-MX"))
    }

    @Test
    fun testLanguageTagsIgnoreCase() {
        assertEquals(Language.of("es-mx"), Language.of("ES-MX"))
        assertEquals(mexican, textFor("ES-mx"))
    }

    @Test
    fun testFallsBackFromARegionToItsLanguage() {
        assertEquals(spanish, textFor("es-AR"))
    }

    @Test
    fun testFallsBackToTheDefaultLanguage() {
        assertEquals(english, textFor("fr"))
        assertEquals(english, textFor())
    }

    @Test
    fun testUsesTheFirstPreferenceThatHasText() {
        assertEquals(spanish, textFor("fr", "es", "en"))
        assertEquals(english, textFor("en", "es"))
    }

    @Test
    fun testKnowsWhichTagsAreValid() {
        listOf("en", "es-MX", "zh-Hant", "fil").forEach { assertTrue(Language.of(it).isValid, it) }
        listOf("", "e", "*", "en_US", "not a language", "toolong").forEach {
            assertFalse(Language.of(it).isValid, it)
        }
    }

    @Test
    fun testATagIsItsOwnTextForJson() {
        assertEquals("es-mx", Language.of("es-MX").toString())
        assertEquals(Language.of("es"), Language.of("es-MX").base)
    }
}
