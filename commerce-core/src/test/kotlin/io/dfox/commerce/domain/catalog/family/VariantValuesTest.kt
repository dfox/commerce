package io.dfox.commerce.domain.catalog.family

import io.dfox.commerce.domain.catalog.product.ProductAttributes
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.Required
import kotlin.test.Test
import kotlin.test.assertEquals

class VariantValuesTest {

    private val color = AttributeId.random()
    private val size = AttributeId.random()

    @Test
    fun `values that differ only in space around them or their order are equal`() {
        assertEquals(
            VariantValues.parse(mapOf(color to "Black", size to "M")).unwrap(),
            VariantValues.parse(mapOf(size to "M", color to " Black ")).unwrap()
        )
    }

    @Test
    fun `are a product's own where it has exactly one for each`() {
        val own = ProductAttributes.parse(mapOf(color to listOf("Black"), size to listOf("M", "L"))).unwrap()

        assertEquals(VariantValues.parse(mapOf(color to "Black")).unwrap(), VariantValues.of(own, setOf(color)).unwrap())
        assertEquals(setOf(size), VariantValues.of(own, setOf(color, size)).getError())
        assertEquals(setOf(size), VariantValues.of(ProductAttributes.NONE, setOf(size)).getError())
    }

    @Test
    fun `each invalid value is reported under its attribute`() {
        assertEquals(
            listOf(FieldInvalid(color.toString(), Required), FieldInvalid(size.toString(), Required)),
            VariantValues.parse(mapOf(color to "", size to " ")).getError()
        )
    }
}
