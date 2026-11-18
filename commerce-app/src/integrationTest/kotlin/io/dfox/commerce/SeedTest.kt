package io.dfox.commerce

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.messaging.Sweeper
import io.dfox.commerce.seed.Catalog
import io.dfox.commerce.seed.Fixtures
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.SortLanguage
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Seeding the shop across nodes, where the node that sweeps seeds, and another may take over, and
 * what a shop seeded with the catalog lists and finds
 */
class SeedTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val catalog = Catalog.load()

    /** Sweeps until it has been asked [times] times, as a node does until another takes the sweeping from it */
    private class SweepsFor(times: Int) : Sweeper {
        private val left = AtomicInteger(times)

        override fun sweepsHere(): Boolean = left.getAndDecrement() > 0
    }

    /** Sweeps once [sweeps] is set, as a node does when it takes the sweeping over */
    private class TakesOver : Sweeper {
        @Volatile
        var sweeps = false

        override fun sweepsHere(): Boolean = sweeps
    }

    @Test
    fun testANodeThatTakesOverTheSweepingFinishesASeedThatStoppedPartWay() = runBlocking {
        // Asked once as it starts, and then once before each product, so it seeds four
        val first = servers.dependencies(SweepsFor(times = 5))
        val sweeper = TakesOver()
        val second = servers.dependencies(sweeper)
        val secondSeeder = second.seeder()
        first.seeder().seedShop()
        secondSeeder.seedShop()
        assertTrue(Fixtures.products.any { product -> findBySku(second, product.sku) == null })

        sweeper.sweeps = true
        secondSeeder.seedShop()

        assertEveryProductSeededOnce(second)
    }

    @Test
    fun testTwoNodesSeedingAtOnceReceiveEachProductsStockOnce() = runBlocking(Dispatchers.Default) {
        val nodes = listOf(servers.dependencies(), servers.dependencies())

        nodes.map { node -> async { node.seeder().seedShop() } }.awaitAll()

        assertEveryProductSeededOnce(nodes.first())
    }

    @Test
    fun testAShopSeededWithTheCatalogCountsItsDepartments() = runBlocking {
        val dependencies = servers.dependencies().seeded(Fixtures.seed + catalog)
        val department = Fixtures.attribute(Fixtures.DEPARTMENT)

        val facets = dependencies.cartService.findFacets(ProductQuery.EVERY, ProductFilter.NONE)
        val departments = facets.single { it.attribute.id == department.id }

        assertEquals(Fixtures.departments.values.toSet(), departments.values.map { it.value.value }.toSet())
        assertEquals(Fixtures.products.size + catalog.products.size, departments.values.sumOf { it.count })
    }

    @Test
    fun testAShopSeededWithTheCatalogListsEveryProductAndFindsThemBySearch() = runBlocking {
        val dependencies = servers.dependencies().seeded(Fixtures.seed + catalog)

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
        val again = servers.dependencies()

        // Seeding again, with the catalog, adds no second photo to the fixtures' products
        val _ = again.seeded(seed)

        val products = seed.products.associate { fixture ->
            fixture.sku to assertNotNull(dependencies.productRepository.findBySku(sku(fixture.sku)))
        }
        products.forEach { (sku, product) -> assertEquals(1, product.photos.size, sku) }
        val mugs = products.filterKeys { it.startsWith("KIT-1101-") }.values.map { it.photos.single() }.toSet()
        assertEquals(1, mugs.size)
        assertTrue(again.photoStore.contains(mugs.single()))
        assertEquals(seed.products.map { it.photo.key }.toSet().size, products.values.map { it.photos.single() }.toSet().size)
    }

    private suspend fun findBySku(node: Dependencies, sku: String) = node.productRepository.findBySku(Sku.of(sku).unwrap())

    private suspend fun assertEveryProductSeededOnce(node: Dependencies) =
        Fixtures.products.forEach { product ->
            val id = assertNotNull(findBySku(node, product.sku), product.sku).id
            assertEquals(Fixtures.seed.stockBySku[product.sku], node.inventoryRepository.findItem(id)?.onHand, product.sku)
        }
}
