package io.dfox.commerce.service.catalog.search

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.product.ProductAttributes
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProductFilterTest {

    private val color = AttributeId.random()
    private val material = AttributeId.random()

    private fun attributes(vararg values: Pair<AttributeId, List<String>>) = ProductAttributes.parse(mapOf(*values)).unwrap()

    @Test
    fun `matches any value picked for each attribute`() {
        val filter = ProductFilter.of(mapOf(color to listOf("Blue", "Red"), material to listOf("Cotton"))).unwrap()

        assertTrue(filter.matches(attributes(color to listOf("Red"), material to listOf("Cotton", "Wool"))))
        assertFalse(filter.matches(attributes(color to listOf("Red"), material to listOf("Wool"))))
        assertFalse(filter.matches(attributes(color to listOf("Red"))))
    }

    @Test
    fun `nothing picked matches every product`() {
        assertTrue(ProductFilter.NONE.matches(ProductAttributes.NONE))
    }
}
