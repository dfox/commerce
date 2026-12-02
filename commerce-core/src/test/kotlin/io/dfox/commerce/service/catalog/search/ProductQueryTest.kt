package io.dfox.commerce.service.catalog.search

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.validation.MaxLengthExceeded
import kotlin.test.Test
import kotlin.test.assertEquals

class ProductQueryTest {

    @Test
    fun `a query keeps what was typed`() {
        assertEquals(" Desk lamp ", ProductQuery.of(" Desk lamp ").unwrap().text)
    }

    @Test
    fun `a blank query is allowed since it lists every product`() {
        assertEquals(ProductQuery.EVERY, ProductQuery.of("").unwrap())
    }

    @Test
    fun `a query longer than the limit is refused`() {
        val tooLong = "a".repeat(ProductQuery.MAX_LENGTH + 1)

        assertEquals(MaxLengthExceeded(ProductQuery.MAX_LENGTH, tooLong.length), ProductQuery.of(tooLong).getError())
    }

    @Test
    fun `a query reads as what was typed`() {
        assertEquals(" Desk lamp ", ProductQuery.of(" Desk lamp ").unwrap().toString())
    }
}
