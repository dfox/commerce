package io.dfox.commerce.seed

import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.product.ProductAttributes
import com.github.michaelbull.result.unwrap
import kotlin.test.assertNotNull
import io.dfox.commerce.domain.catalog.showcase.Showcase
import com.github.michaelbull.result.getError
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.service.now
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatalogTest {

    private val catalog = Catalog.load()

    @Test
    fun testTheCatalogHasEnoughProductsToMakeSearchingWorthIt() {
        assertTrue(catalog.products.size in 500..1000, "${catalog.products.size} products")
    }

    @Test
    fun testEveryProductIsOneTheCatalogWouldAccept() {
        catalog.products.forEach { product ->
            val created = Product.create(
                id = ProductId.random(),
                sku = product.sku,
                texts = product.texts,
                attributes = product.attributeValues,
                price = BigDecimal.valueOf(product.priceMinorUnits, 2),
                createdAt = now()
            )
            assertNull(created.getError(), product.sku)
        }
    }

    @Test
    fun testTheFeaturedProductsAreInTheCatalogAndFillTheShowcase() {
        val skus = catalog.products.map { it.sku }.toSet()

        assertEquals(Showcase.MAX_PRODUCTS, catalog.featuredSkus.toSet().size)
        assertEquals(emptyList(), catalog.featuredSkus.filterNot { it in skus })
        assertEquals(catalog.featuredSkus, (Fixtures.seed + catalog).featuredSkus)
    }

    @Test
    fun testEverySkuIsUniqueIncludingAgainstTheSmallShop() {
        val skus = (Fixtures.products + catalog.products).map { it.sku }

        assertEquals(skus.distinct(), skus)
    }

    @Test
    fun testAVariantIsNamedAfterItsBaseAndCostsWhatItDoesUnlessItsOwnPriceIsGiven() {
        val products = catalog.products.associateBy { it.sku }

        val mug = products.getValue("KIT-1101-SAG")
        assertEquals("Speckled Stoneware Mug, Sage Green", mug.name)
        assertEquals("Taza de gres moteado, verde salvia", mug.spanishName)
        assertEquals(1600, mug.priceMinorUnits)
        assertEquals(3900, products.getValue("KIT-1103-20").priceMinorUnits)
        // A product with no variants keeps its own SKU
        assertEquals("Chef's Knife", products.getValue("KIT-1106").name)
    }

    @Test
    fun testAVariantHasTheValuesItsNameGivesAndEveryProductHasItsDepartment() {
        val products = catalog.products.associateBy { it.sku }
        fun valuesOf(sku: String, key: String) = products.getValue(sku).attributeValues[Fixtures.attribute(key).id]

        assertEquals(listOf("Sage Green"), valuesOf("KIT-1101-SAG", "color"))
        assertEquals(listOf("Kitchen"), valuesOf("KIT-1101-SAG", Fixtures.DEPARTMENT))
        assertEquals(listOf("White"), valuesOf("APP-1501-WHT-S", "color"))
        assertEquals(listOf("Size S"), valuesOf("APP-1501-WHT-S", "size"))
        // A jigsaw's pictures aren't values of any attribute
        assertEquals(setOf(Fixtures.attribute(Fixtures.DEPARTMENT).id), products.values.first { it.sku.startsWith("TOY-9101") }.attributeValues.keys)
    }

    @Test
    fun testEveryFamilyIsOneTheCatalogWouldAcceptWithEachOfItsProducts() {
        val products = catalog.products.associateBy { it.sku }

        catalog.families.forEach { fixture ->
            val created = ProductFamily.create(fixture.id, fixture.texts, fixture.attributes, now()).unwrap()
            val _ = fixture.productSkus.fold(ProductFamily.applyCreate(created)) { family, sku ->
                val attributes = ProductAttributes.parse(products.getValue(sku).attributeValues).unwrap()
                val values = VariantValues.of(attributes, family.attributes.toSet()).unwrap()
                family.applyEvent(assertNotNull(family.addProduct(ProductId.random(), values, now()).unwrap(), sku))
            }
        }
    }

    @Test
    fun testAFamilyHasItsBasesNameAndEachOfItsVariants() {
        val mug = catalog.families.single { it.sku == "KIT-1101" }

        assertEquals("Speckled Stoneware Mug", mug.texts.getValue("en").name)
        assertEquals("Taza de gres moteado", mug.texts.getValue("es").name)
        assertEquals(listOf("color"), mug.attributeKeys)
        assertEquals(catalog.products.map { it.sku }.filter { it.startsWith("KIT-1101-") }, mug.productSkus)
        // A jigsaw's pictures aren't values of any attribute, so nothing says how they'd differ
        assertTrue(catalog.families.none { it.sku == "TOY-9101" })
    }

    @Test
    fun testStockIsOnlyForProductsInTheCatalogAndSomeAreLowOrSoldOut() {
        val skus = catalog.products.map { it.sku }.toSet()

        assertTrue(skus.containsAll(catalog.stockBySku.keys))
        assertTrue(catalog.stockBySku.values.all { it > 0 })
        assertTrue(skus.any { it !in catalog.stockBySku }, "Nothing is sold out")
        assertTrue(catalog.stockBySku.values.any { it < 5 }, "Nothing is low")
    }
}
