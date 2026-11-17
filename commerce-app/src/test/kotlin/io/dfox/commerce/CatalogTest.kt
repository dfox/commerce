package io.dfox.commerce

import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.messaging.topics
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.TestServers
import com.github.michaelbull.result.getError
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.service.now
import kotlinx.coroutines.runBlocking
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import io.dfox.commerce.domain.catalog.product.sku
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.service.catalog.search.ProductFilter

class CatalogTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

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
    fun testAShopSeededWithTheCatalogCountsItsDepartments() = runBlocking {
        val dependencies = Dependencies(
            topics = servers.topics(),
            searchIndex = servers.searchIndex(IndexedProductSearch.SORTS),
            photoStore = servers.photoStore,
            aggregates = servers.aggregates,
            salesReport = servers.salesReport,
            seed = Fixtures.seed + catalog
        ).seeded()
        val department = Fixtures.attribute(Fixtures.DEPARTMENT)

        val facets = dependencies.cartService.findFacets(ProductQuery.EVERY, ProductFilter.NONE)
        val departments = facets.single { it.attribute.id == department.id }

        assertEquals(Fixtures.departments.values.toSet(), departments.values.map { it.value.value }.toSet())
        assertEquals(Fixtures.products.size + catalog.products.size, departments.values.sumOf { it.count })
    }

    @Test
    fun testStockIsOnlyForProductsInTheCatalogAndSomeAreLowOrSoldOut() {
        val skus = catalog.products.map { it.sku }.toSet()

        assertTrue(skus.containsAll(catalog.stockBySku.keys))
        assertTrue(catalog.stockBySku.values.all { it > 0 })
        assertTrue(skus.any { it !in catalog.stockBySku }, "Nothing is sold out")
        assertTrue(catalog.stockBySku.values.any { it < 5 }, "Nothing is low")
    }

    @Test
    fun testAShopSeededWithTheCatalogListsEveryProductAndFindsThemBySearch() = runBlocking {
        val dependencies = Dependencies(
            topics = servers.topics(),
            searchIndex = servers.searchIndex(IndexedProductSearch.SORTS),
            photoStore = servers.photoStore,
            aggregates = servers.aggregates,
            salesReport = servers.salesReport,
            seed = Fixtures.seed + catalog
        ).seeded()

        val listed = generateSequence(dependencies.adminService.findProducts(SortLanguage.ENGLISH)) { page ->
            page.next?.let { next -> runBlocking { dependencies.adminService.findProducts(SortLanguage.ENGLISH, after = next) } }
        }.flatMap { it.items }.toList()
        val mugs = dependencies.cartService.findProducts(SortLanguage.SPANISH, ProductQuery.of("taza gres").unwrap()).items

        assertEquals(Fixtures.products.size + catalog.products.size, listed.size)
        assertEquals(6, mugs.size)
        assertEquals(catalog.stockBySku["KIT-1101-SAG"] ?: 0, listed.single { it.product.sku.value == "KIT-1101-SAG" }.stock.onHand)
    }

    @Test
    fun testEverySeededProductHasOnePhotoWhichAVariantSharesWithTheOthersOfItsProduct() = runBlocking {
        val dependencies = servers.dependencies().seeded()
        val seed = Fixtures.seed + catalog
        val again = Dependencies(
            topics = servers.topics(),
            searchIndex = servers.searchIndex(IndexedProductSearch.SORTS),
            photoStore = servers.photoStore,
            aggregates = servers.aggregates,
            salesReport = servers.salesReport,
            seed = seed
        )

        // Seeding again, with the catalog, adds no second photo to the fixtures' products
        val _ = again.seeded()

        val products = seed.products.associate { fixture ->
            fixture.sku to assertNotNull(dependencies.productRepository.findBySku(sku(fixture.sku)))
        }
        products.forEach { (sku, product) -> assertEquals(1, product.photos.size, sku) }
        val mugs = products.filterKeys { it.startsWith("KIT-1101-") }.values.map { it.photos.single() }.toSet()
        assertEquals(1, mugs.size)
        assertTrue(again.photoStore.contains(mugs.single()))
        assertEquals(seed.products.map { it.photo.key }.toSet().size, products.values.map { it.photos.single() }.toSet().size)
    }
}
