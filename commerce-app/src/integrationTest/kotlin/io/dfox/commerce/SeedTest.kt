package io.dfox.commerce

import java.util.Locale
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.seed.Catalog
import io.dfox.commerce.seed.Fixtures
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.SortLanguage
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A shop seeded with the catalog, as a node seeds it, and what it then lists and finds. What the
 * seeder saves and passes over is tested against mocks, in commerce-seed's SeederTest.
 */
class SeedTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val catalog = Catalog.load()

    @Test
    fun `a shop seeded with the catalog counts its departments`() = runBlocking {
        val dependencies = servers.dependencies().seeded(Fixtures.seed + catalog)
        val department = Fixtures.attribute(Fixtures.DEPARTMENT)

        val facets = dependencies.cartService.findFacets(ProductQuery.EVERY, ProductFilter.NONE)
        val departments = facets.single { it.attribute.id == department.id }

        assertEquals(Fixtures.departments.values.toSet(), departments.values.map { it.value.value }.toSet())
        // A family counts once, whichever of its products are in it
        val listings = Fixtures.products.size + catalog.products.size - catalog.families.sumOf { it.productSkus.size } + catalog.families.size
        assertEquals(listings, departments.values.sumOf { it.count })
    }

    @Test
    fun `a shop seeded with the catalog lists every product and finds them by search`() = runBlocking {
        val dependencies = servers.dependencies().seeded(Fixtures.seed + catalog)

        val listed = generateSequence(dependencies.adminService.findProducts(SortLanguage.ENGLISH)) { page ->
            page.next?.let { next -> runBlocking { dependencies.adminService.findProducts(SortLanguage.ENGLISH, after = next) } }
        }.flatMap { it.items }.toList()
        val mugs = dependencies.cartService.findListings(SortLanguage.SPANISH, ProductQuery.of("taza gres").unwrap()).items

        assertEquals(Fixtures.products.size + catalog.products.size, listed.size)
        val mug = mugs.single()
        assertEquals("Taza de gres moteado", mug.family?.family?.translations?.textFor(Locale.LanguageRange.parse("es"))?.name)
        assertEquals(6, mug.family?.products?.size)
        assertEquals(catalog.stockBySku["KIT-1101-SAG"] ?: 0, listed.single { it.product.sku.value == "KIT-1101-SAG" }.stock.onHand)
    }

    @Test
    fun `every seeded product has one photo of its own even a variant`() = runBlocking {
        val dependencies = servers.dependencies().seeded()
        val seed = Fixtures.seed + catalog
        val again = servers.dependencies()

        // Seeding again, with the catalog, adds no second photo to the fixtures' products
        val _ = again.seeded(seed)

        val products = seed.products.associate { fixture ->
            fixture.sku to assertNotNull(dependencies.productRepository.findBySku(sku(fixture.sku)))
        }
        products.forEach { (sku, product) -> assertEquals(1, product.photos.size, sku) }
        val photos = products.values.map { it.photos.single() }
        assertEquals(products.size, photos.toSet().size)
        val mugs = products.filterKeys { it.startsWith("KIT-1101-") }.values.map { it.photos.single() }
        assertTrue(mugs.size > 1)
        mugs.forEach { photo -> assertTrue(again.photoStore.contains(photo)) }
    }

    @Test
    fun `a shop seeded again has the same families`() = runBlocking {
        val dependencies = servers.dependencies().seeded(Fixtures.seed + catalog)
        val families = catalog.families.map { assertNotNull(dependencies.productFamilyRepository.findById(it.id)) }

        val again = servers.dependencies().seeded(Fixtures.seed + catalog)

        assertEquals(families, catalog.families.map { again.productFamilyRepository.findById(it.id) })
        assertEquals(catalog.families.map { it.productSkus.size }, families.map { it.products.size })
    }

    private suspend fun findBySku(node: Dependencies, sku: String) = node.productRepository.findBySku(Sku.of(sku).unwrap())
}
