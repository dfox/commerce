package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import io.dfox.commerce.avro.Money as AvroMoney
import io.dfox.commerce.avro.ProductText as AvroProductText

/** Values the domain refuses, which a record can only hold if it was written by a bug or by hand */
class AvroValuesTest {

    private val attributeId = AttributeId.random().toString()

    private fun text(name: String) = AvroProductText.newBuilder().setName(name).setDescription("A lamp").build()

    /** [result] is refused for a reason that starts with [start] */
    private fun assertRefused(start: String, result: Result<*, EventDecodeFailed>) {
        val reason = assertNotNull(result.getError()).reason
        assertEquals(true, reason.startsWith(start), reason)
    }

    @Test
    fun `an amount that isn't a number or a currency that isn't one can't be read`() {
        assertEquals(
            "Invalid money ten USD: the amount isn't a number",
            assertNotNull(AvroMoney("ten", "USD").toMoney().getError()).reason
        )
        assertEquals(
            "Invalid money 10.00 XXQ: no such currency",
            assertNotNull(AvroMoney("10.00", "XXQ").toMoney().getError()).reason
        )
    }

    @Test
    fun `a SKU or showcase name the domain refuses can't be read`() {
        assertRefused("Invalid SKU", "has space".toSku())
        assertRefused("Invalid showcase name", " ".toShowcaseName())
    }

    @Test
    fun `text the domain refuses can't be read`() {
        assertRefused("Invalid text for en", mapOf("en" to text("")).toTranslations())
        assertRefused("Invalid translations", mapOf("es" to text("Lámpara")).toTranslations())
    }

    @Test
    fun `attributes the domain refuses can't be read`() {
        assertRefused("Invalid attribute ID not-an-id", mapOf("not-an-id" to listOf("Blue")).toAttributes())
        assertRefused("Invalid attributes", mapOf(attributeId to listOf(" ")).toAttributes())
    }

    @Test
    fun `variant values the domain refuses can't be read`() {
        assertRefused("Invalid attribute ID not-an-id", mapOf("not-an-id" to "Blue").toVariantValues())
        assertRefused("Invalid variant values", mapOf(attributeId to " ").toVariantValues())
    }

    @Test
    fun `attribute names the domain refuses can't be read`() {
        assertRefused("Invalid attribute names", mapOf("es" to "Color").toAttributeNames())
    }
}
