package io.dfox.commerce.domain.catalog.published

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.validation.MaxLengthExceeded
import io.dfox.commerce.validation.PatternMismatch
import kotlin.test.Test
import kotlin.test.assertEquals

class SkuTest {

    @Test
    fun `holds a valid SKU`() {
        val longest = "x".repeat(Sku.MAX_LENGTH)

        assertEquals("KIT-1001", Sku.of("KIT-1001").unwrap().value)
        assertEquals(longest, Sku.of(longest).unwrap().value)
        assertEquals("KIT-1001", Sku.of("KIT-1001").unwrap().toString())
    }

    @Test
    fun `rejects a too long SKU`() {
        val tooLong = "x".repeat(Sku.MAX_LENGTH + 1)

        assertEquals(MaxLengthExceeded(Sku.MAX_LENGTH, tooLong.length), Sku.of(tooLong).getError())
    }

    @Test
    fun `rejects an empty SKU or one with spaces`() {
        listOf("", " ", "has space", " KIT-1001", "KIT\t1001").forEach { value ->
            assertEquals(PatternMismatch("\\S+", value), Sku.of(value).getError(), value)
        }
    }

    @Test
    fun `SKUs with the same value are equal`() {
        assertEquals(Sku.of("KIT-1001").unwrap(), Sku.of("KIT-1001").unwrap())
    }

    @Test
    fun `SKUs sort by their value`() {
        val (a, b) = listOf(Sku.of("KIT-1002").unwrap(), Sku.of("KIT-1001").unwrap()).sorted()

        assertEquals(listOf("KIT-1001", "KIT-1002"), listOf(a.value, b.value))
    }
}
