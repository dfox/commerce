package io.dfox.commerce.domain.catalog.product

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.MaxLengthExceeded
import kotlin.test.Test
import kotlin.test.assertEquals

class ProductAttributesTest {

    private val color = AttributeId.random()
    private val material = AttributeId.random()

    private fun value(value: String) = AttributeValue.of(value).unwrap()

    @Test
    fun `parse trims values and keeps a repeated one once`() {
        val attributes = ProductAttributes.parse(mapOf(color to listOf(" Blue", "Blue ", "Red"))).unwrap()

        assertEquals(mapOf(color to setOf(value("Blue"), value("Red"))), attributes.byAttribute)
    }

    @Test
    fun `parse leaves out an attribute with no values`() {
        val attributes = ProductAttributes.parse(mapOf(color to listOf("Blue"), material to emptyList())).unwrap()

        assertEquals(setOf(color), attributes.ids)
    }

    @Test
    fun `parse keeps values that differ only in case apart`() {
        val attributes = ProductAttributes.parse(mapOf(color to listOf("Blue", "blue"))).unwrap()

        assertEquals(setOf(value("Blue"), value("blue")), attributes.byAttribute.getValue(color))
    }

    @Test
    fun `parse reports every problem under its attribute and place`() {
        val long = "x".repeat(AttributeValue.MAX_LENGTH + 1)

        assertEquals(
            listOf(
                FieldInvalid(color.toString(), FieldInvalid("0", MaxLengthExceeded(AttributeValue.MAX_LENGTH, long.length))),
                FieldInvalid(material.toString(), FieldInvalid("1", MaxLengthExceeded(AttributeValue.MAX_LENGTH, long.length)))
            ),
            ProductAttributes.parse(mapOf(color to listOf(long), material to listOf("Cotton", long))).getError()
        )
    }
}
