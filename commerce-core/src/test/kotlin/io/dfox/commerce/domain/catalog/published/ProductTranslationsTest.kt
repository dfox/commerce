package io.dfox.commerce.domain.catalog.published

import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.validation.FieldInvalid
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.validation.Required
import io.dfox.commerce.validation.DuplicateKey
import io.dfox.commerce.validation.MalformedLanguageTag
import io.dfox.commerce.validation.MaxLengthExceeded
import io.dfox.commerce.validation.MissingKey
import io.dfox.commerce.validation.NoLanguage
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class ProductTranslationsTest {

    private val english = ProductText.of("Lamp", "A lamp").unwrap()
    private val spanish = ProductText.of("Lámpara", "Una lámpara").unwrap()
    private val mexican = ProductText.of("Lamparita", "Una lamparita").unwrap()
    private val translations = ProductTranslations.of(
        mapOf(
            ProductTranslations.DEFAULT_LOCALE to english,
            Locale.forLanguageTag("es") to spanish,
            Locale.forLanguageTag("es-MX") to mexican
        )
    ).unwrap()

    private fun textFor(header: String) = translations.textFor(Locale.LanguageRange.parse(header))

    @Test
    fun `finds the exact locale`() {
        assertEquals(spanish, textFor("es"))
        assertEquals(mexican, textFor("es-MX"))
    }

    @Test
    fun `tags ignore case`() {
        assertEquals(Locale.forLanguageTag("es-MX"), Locale.forLanguageTag("ES-mx"))
        assertEquals(mexican, textFor("ES-mx"))
    }

    @Test
    fun `falls back from a region to its language`() {
        assertEquals(spanish, textFor("es-AR"))
    }

    @Test
    fun `falls back to the default language`() {
        assertEquals(english, textFor("fr"))
        assertEquals(english, textFor("*"))
        assertEquals(english, translations.textFor(emptyList()))
    }

    @Test
    fun `uses the most preferred match`() {
        assertEquals(spanish, textFor("fr, es;q=0.8, en;q=0.5"))
        assertEquals(english, textFor("es;q=0.5, en;q=0.9"))
    }

    @Test
    fun `a name cannot be blank or too long`() {
        val tooLong = "x".repeat(Product.MAX_NAME_LENGTH + 1)

        assertEquals(listOf(FieldInvalid("name", Required)), ProductText.of(" ", "A description").getError())
        assertEquals(
            listOf(FieldInvalid("name", MaxLengthExceeded(Product.MAX_NAME_LENGTH, tooLong.length))),
            ProductText.of(tooLong, "A description").getError()
        )
    }

    @Test
    fun `text is trimmed before its length is checked`() {
        val longest = "x".repeat(Product.MAX_NAME_LENGTH)

        val text = ProductText.of("  Lamp  ", " $longest ").unwrap()

        assertEquals("Lamp", text.name)
        assertEquals(longest, text.description)
        assertEquals(longest, ProductText.of(" $longest ", "A description").unwrap().name)
    }

    @Test
    fun `reports the name and description together`() {
        val tooLong = "x".repeat(Product.MAX_DESCRIPTION_LENGTH + 1)

        assertEquals(
            listOf(
                FieldInvalid("name", Required),
                FieldInvalid("description", MaxLengthExceeded(Product.MAX_DESCRIPTION_LENGTH, tooLong.length))
            ),
            ProductText.of(" ", tooLong).getError()
        )
    }

    @Test
    fun `the default language is required`() {
        assertEquals(
            listOf(MissingKey(ProductTranslations.DEFAULT_LOCALE)),
            ProductTranslations.of(mapOf(Locale.forLanguageTag("es") to spanish)).getError()
        )
    }

    @Test
    fun `rejects a locale with no language`() {
        assertEquals(
            listOf(FieldInvalid("und", NoLanguage(Locale.ROOT))),
            ProductTranslations.of(mapOf(ProductTranslations.DEFAULT_LOCALE to english, Locale.ROOT to english)).getError()
        )
    }

    @Test
    fun `parses tags as given into locales`() {
        val parsed = ProductTranslations.parse(
            mapOf("en" to ProductTextInput("Lamp", "A description"), "ES-mx" to ProductTextInput("Lamparita", "A description"))
        ).unwrap()

        assertEquals(setOf(Locale.ENGLISH, Locale.forLanguageTag("es-MX")), parsed.byLocale.keys)
    }

    @Test
    fun `parse reports a tag and its text together under the tag as given`() {
        assertEquals(
            listOf(
                FieldInvalid("en_US", MalformedLanguageTag("en_US")),
                FieldInvalid("en_US", FieldInvalid("name", Required))
            ),
            ProductTranslations.parse(
                mapOf("en" to ProductTextInput("Lamp", "A description"), "en_US" to ProductTextInput(" ", "A description"))
            ).getError()
        )
    }

    @Test
    fun `a tag that is only partly well formed is refused rather than cut short`() {
        assertEquals(
            listOf(FieldInvalid("es-MX-!!", MalformedLanguageTag("es-MX-!!"))),
            ProductTranslations.parse(
                mapOf("en" to ProductTextInput("Lamp", "A description"), "es-MX-!!" to ProductTextInput("Lámpara", "A description"))
            ).getError()
        )
    }

    @Test
    fun `parse reports every tag for the same locale`() {
        val mexico = Locale.forLanguageTag("es-MX")

        assertEquals(
            listOf(
                FieldInvalid("es-MX", DuplicateKey(mexico)),
                FieldInvalid("es-mx", DuplicateKey(mexico)),
                FieldInvalid("es-MX-u-ca-gregory", DuplicateKey(mexico))
            ),
            ProductTranslations.parse(
                mapOf(
                    "en" to ProductTextInput("Lamp", "A description"),
                    "es-MX" to ProductTextInput("Lamparita", "A description"),
                    "es-mx" to ProductTextInput("Lámpara", "A description"),
                    "es-MX-u-ca-gregory" to ProductTextInput("Lámpara", "A description")
                )
            ).getError()
        )
    }
}
