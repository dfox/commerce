package io.dfox.commerce.domain.catalog.attribute

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.MissingKey
import io.dfox.commerce.validation.Required
import io.dfox.commerce.validation.ValidationErrors
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class AttributeTest {

    private val id = AttributeId.random()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    // Version 0, named Color in English and Color in Spanish
    private fun color() = Attribute.applyCreate(Attribute.create(id, mapOf("en" to "Color", "es" to "Color"), at).unwrap())

    @Test
    fun `create starts at version zero with its names`() {
        val attribute = color()

        assertEquals(0, attribute.version)
        assertEquals(at, attribute.createdAt)
        assertEquals("Color", attribute.names.defaultName())
        assertEquals("Color", attribute.names.nameFor(Locale.LanguageRange.parse("es-MX")))
    }

    @Test
    fun `create needs a name in the default language`() {
        assertEquals(
            listOf(FieldInvalid("names", ValidationErrors(listOf(MissingKey(Locale.ENGLISH))))),
            Attribute.create(id, mapOf("es" to "Color"), at).getError()
        )
    }

    @Test
    fun `create reports a blank name under its tag`() {
        assertEquals(
            listOf(FieldInvalid("names", ValidationErrors(listOf(FieldInvalid("es", Required))))),
            Attribute.create(id, mapOf("en" to "Color", "es" to " "), at).getError()
        )
    }

    @Test
    fun `rename gives the new names as the next version`() {
        val event = assertNotNull(color().rename(mapOf("en" to "Color"), at).unwrap())
        val renamed = color().applyEvent(event)

        assertEquals(1, renamed.version)
        assertEquals(mapOf(Locale.ENGLISH to "Color"), renamed.names.byLocale)
    }

    @Test
    fun `rename gives no event when the names are the same`() {
        assertNull(color().rename(mapOf("en" to "Color ", "es" to "Color"), at).unwrap())
    }

    @Test
    fun `apply event rejects an event out of sequence`() {
        val event = AttributeRenamed(id, sequenceNumber = 2, createdAt = at, names = color().names)

        assertFailsWith<IllegalStateException> { color().applyEvent(event) }
    }

    @Test
    fun `apply event rejects another attribute's event`() {
        val event = AttributeRenamed(AttributeId.random(), sequenceNumber = 1, createdAt = at, names = color().names)

        assertFailsWith<IllegalStateException> { color().applyEvent(event) }
    }
}
