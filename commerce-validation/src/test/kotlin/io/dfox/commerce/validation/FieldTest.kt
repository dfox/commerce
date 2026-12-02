package io.dfox.commerce.validation

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlin.test.Test
import kotlin.test.assertEquals

class FieldTest {

    /** Something with a property to tag checks with */
    private class Thing(val name: String)

    @Test
    fun `a field passes a value through and tags an error with the property's name`() {
        assertEquals("lamp", Thing::name.field(Ok("lamp")).unwrap())
        assertEquals(FieldInvalid("name", Required), Thing::name.field(Err(Required)).getError())
    }
}
