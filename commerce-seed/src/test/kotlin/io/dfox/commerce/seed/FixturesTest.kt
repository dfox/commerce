package io.dfox.commerce.seed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The small shop that tests seed, whose products each show a case the UI handles */
class FixturesTest {

    private val stock = Fixtures.products.map { product -> Fixtures.stockBySku[product.sku] ?: 0 }

    @Test
    fun `the shop has healthy low and out of stock products`() {
        assertTrue(stock.any { it >= 10 })
        assertTrue(stock.any { it in 1..3 })
        assertEquals(1, stock.count { it == 0 })
    }

    @Test
    fun `the featured products are in stock so a test can buy one`() {
        assertEquals(emptyList(), Fixtures.featuredSkus.filterNot { (Fixtures.stockBySku[it] ?: 0) > 0 })
    }

    @Test
    fun `every product is translated into Spanish`() {
        Fixtures.products.forEach { product ->
            assertNotEquals(product.name, product.spanishName, product.sku)
            assertNotEquals(product.description, product.spanishDescription, product.sku)
        }
    }

    @Test
    fun `every product has a price`() {
        assertTrue(Fixtures.products.all { it.priceMinorUnits > 0 })
    }
}
