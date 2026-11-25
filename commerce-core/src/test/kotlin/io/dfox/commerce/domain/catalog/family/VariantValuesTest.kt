package io.dfox.commerce.domain.catalog.family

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
    fun testValuesThatDifferOnlyInSpaceAroundThemOrTheirOrderAreEqual() {
        assertEquals(
            VariantValues.parse(mapOf(color to "Black", size to "M")).unwrap(),
            VariantValues.parse(mapOf(size to "M", color to " Black ")).unwrap()
        )
    }

    @Test
    fun testEachInvalidValueIsReportedUnderItsAttribute() {
        assertEquals(
            listOf(FieldInvalid(color.toString(), Required), FieldInvalid(size.toString(), Required)),
            VariantValues.parse(mapOf(color to "", size to " ")).getError()
        )
    }
}
