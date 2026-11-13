package io.dfox.commerce.service.catalog.search

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.validation.MaxLengthExceeded
import kotlin.test.Test
import kotlin.test.assertEquals

class ProductQueryTest {

    @Test
    fun testAQueryKeepsWhatWasTyped() {
        assertEquals(" Desk lamp ", ProductQuery.of(" Desk lamp ").unwrap().text)
    }

    @Test
    fun testABlankQueryIsAllowedSinceItListsEveryProduct() {
        assertEquals(ProductQuery.EVERY, ProductQuery.of("").unwrap())
    }

    @Test
    fun testAQueryLongerThanTheLimitIsRefused() {
        val tooLong = "a".repeat(ProductQuery.MAX_LENGTH + 1)

        assertEquals(MaxLengthExceeded(ProductQuery.MAX_LENGTH, tooLong.length), ProductQuery.of(tooLong).getError())
    }
}
