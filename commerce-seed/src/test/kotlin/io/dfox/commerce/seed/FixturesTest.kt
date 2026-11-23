package io.dfox.commerce.seed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The small shop that tests seed, whose products each show a case the UI handles */
class FixturesTest {

    private val stock = Fixtures.products.map { product -> Fixtures.stockBySku[product.sku] ?: 0 }

    @Test
    fun testTheShopHasHealthyLowAndOutOfStockProducts() {
        assertTrue(stock.any { it >= 10 })
        assertTrue(stock.any { it in 1..3 })
        assertEquals(1, stock.count { it == 0 })
    }

    @Test
    fun testTheFeaturedProductsAreInStockSoATestCanBuyOne() {
        assertEquals(emptyList(), Fixtures.featuredSkus.filterNot { (Fixtures.stockBySku[it] ?: 0) > 0 })
    }

    @Test
    fun testEveryProductIsTranslatedIntoSpanish() {
        Fixtures.products.forEach { product ->
            assertNotEquals(product.name, product.spanishName, product.sku)
            assertNotEquals(product.description, product.spanishDescription, product.sku)
        }
    }

    @Test
    fun testEveryProductHasAPrice() {
        assertTrue(Fixtures.products.all { it.priceMinorUnits > 0 })
    }
}
