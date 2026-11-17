package io.dfox.commerce.infrastructure.catalog.search

import io.dfox.commerce.infrastructure.productRepository
import kotlin.time.Duration.Companion.milliseconds
import io.dfox.commerce.infrastructure.messaging.Subscription
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.product.toInput
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.service.catalog.search.ProductCursor
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.AttributeValueCount
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.SortLanguage
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Instant

class IndexedProductSearchTest {

    // An event that failed can be tried again straight away
    private val servers = TestServers(retryDelay = Duration.ZERO)

    @AfterTest
    fun closeServers() = servers.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val log = servers.log(TopicSpecs.products)
    private val productRepository = servers.productRepository()
    private val index = servers.searchIndex(IndexedProductSearch.SORTS)
    private val serviceLog = RecordingServiceLog()
    private val search = IndexedProductSearch(log, productRepository, index, serviceLog)
    private val color = AttributeId.random()
    private val material = AttributeId.random()

    @Test
    fun testFindsAProductOnceItsSubscriptionHasRun() = runBlocking {
        val lamp = create("LAMP-1", "Desk lamp")
        assertEquals(emptyList(), find("lamp"))

        val _ = indexed(search)

        assertEquals(listOf(lamp), find("lamp"))
    }

    @Test
    fun testFindsAProductByTheStartOfItsSkuOrOfAWordOfItsNameInAnyLanguage() = runBlocking {
        val lamp = create("LAMP-1", "Desk lamp", spanish = "Lámpara de escritorio")
        val chair = create("CHAIR-1", "Office chair")
        val _ = indexed(search)

        assertEquals(listOf(lamp), find("lamp-"))
        assertEquals(listOf(lamp), find("escri"))
        assertEquals(listOf(chair), find("OFFICE CH"))
        assertEquals(emptyList(), find("sofa"))
    }

    @Test
    fun testFindsAProductByItsDescriptionAfterThoseFoundByName() = runBlocking {
        val shade = create("SHADE-1", "Abat-jour", description = "A linen shade for any lamp")
        val lamp = create("LAMP-1", "Desk lamp")
        val chair = create("CHAIR-1", "Office chair")
        val _ = indexed(search)

        assertEquals(listOf(lamp, shade), find("lamp"))
        assertEquals(listOf(shade), find("linen"))
        assertEquals(emptyList(), find("for"))
        assertEquals(listOf(chair), find("chair"))
    }

    @Test
    fun testListsProductsByTheirNamesInTheLanguageAskedFor() = runBlocking {
        val apple = create("A-1", "Apple", spanish = "Manzana")
        val banana = create("B-1", "Banana", spanish = "Plátano")
        // No Spanish name, so it sorts by its English one there too
        val cherry = create("C-1", "Cherry")
        val _ = indexed(search)

        assertEquals(listOf(apple, banana, cherry), find("", SortLanguage.ENGLISH))
        assertEquals(listOf(cherry, apple, banana), find("", SortLanguage.SPANISH))
    }

    @Test
    fun testOrderIgnoresCaseAndAccentsAndPutsAShorterNameFirst() = runBlocking {
        val shade = create("S-1", "lamp shade")
        val accented = create("L-2", "Lámpara")
        val lamp = create("L-1", "Lamp")
        val _ = indexed(search)

        assertEquals(listOf(lamp, shade, accented), find(""))
    }

    @Test
    fun testProductsWithTheSameNameAreInSkuOrder() = runBlocking {
        val second = create("LAMP-2", "Lamp")
        val first = create("LAMP-1", "Lamp")
        val _ = indexed(search)

        assertEquals(listOf(first, second), find("lamp"))
    }

    @Test
    fun testReadsAPageAtATimeFromTheCursor() = runBlocking {
        val products = (1..5).map { create("SKU-$it", "Lamp $it") }
        val _ = indexed(search)

        val first = search.search(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, after = null, size = 2)
        val second = search.search(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, first.next, size = 2)
        val last = search.search(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, second.next, size = 2)

        assertEquals(products.take(2), first.items)
        assertEquals(products[1], first.next?.productId)
        assertEquals(products.subList(2, 4), second.items)
        assertEquals(products.drop(4), last.items)
        assertNull(last.next)
    }

    @Test
    fun testAChangedNameMovesTheProductAndChangesWhatFindsIt() = runBlocking {
        val lamp = create("LAMP-1", "Desk lamp")
        val chair = create("CHAIR-1", "Office chair")
        val _ = indexed(search)

        rename(lamp, "Floor lamp")
        val _ = indexed(search)

        assertEquals(emptyList(), find("desk"))
        assertEquals(listOf(lamp), find("floor"))
        assertEquals(listOf(lamp, chair), find(""))
    }

    @Test
    fun testAnEarlierEventHandledAfterALaterOneLeavesTheLatestVersion() = runBlocking {
        val lamp = create("LAMP-1", "Desk lamp")
        rename(lamp, "Floor lamp")

        // Both events are handled once the copy has the rename, so each writes the latest version
        val run = indexed(search)

        assertEquals(2, run.handled)
        assertEquals(listOf(lamp), find("floor"))
        assertEquals(emptyList(), find("desk"))
    }

    @Test
    fun testAnEventTheCopyDoesNotHaveYetIsReportedAndTriedAgain() = runBlocking {
        val behind = BehindProductRepository(productRepository)
        val search = IndexedProductSearch(log, behind, index, serviceLog)
        val lamp = create("LAMP-1", "Desk lamp")

        val first = indexed(search)

        assertTrue(first.failed)
        assertEquals(listOf(ProductCopyBehind(lamp, 0)), serviceLog.errors)
        assertEquals(emptyList(), find("lamp"))

        behind.caughtUp = true
        val _ = indexed(search)

        assertEquals(listOf(lamp), find("lamp"))
    }

    @Test
    fun testARebuildIndexesEveryProductFromTheTopic() = runBlocking {
        val lamp = create("LAMP-1", "Desk lamp")
        val chair = create("CHAIR-1", "Office chair")
        rename(chair, "Armchair")

        assertEquals(2, search.rebuild())

        assertEquals(listOf(chair, lamp), find(""))
        assertEquals(listOf(chair), find("arm"))
    }

    @Test
    fun testARebuildGivesTheSameListsAsKeepingUp() = runBlocking {
        val lamp = create("LAMP-1", "Desk lamp", spanish = "Lámpara")
        val _ = create("CHAIR-1", "Office chair", spanish = "Silla")
        rename(lamp, "Floor lamp")
        val _ = indexed(search)
        val kept = SortLanguage.entries.associateWith { find("", it) }

        val _ = search.rebuild()

        assertEquals(kept, SortLanguage.entries.associateWith { find("", it) })
    }

    @Test
    fun testARebuildReadsMoreThanOneBatch() = runBlocking {
        repeat(150) { val _ = create("SKU-%03d".format(it), "Product %03d".format(it)) }

        assertEquals(150, search.rebuild())

        assertEquals(150, search.search(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, after = null, size = 200).items.size)
    }

    @Test
    fun testBuildsANewIndexEvenIfItsSubscriptionPutAProductInItFirst() = runBlocking {
        val lamp = create("LAMP-1", "Desk lamp")
        val _ = indexed(search)
        // A new index, as after OpenSearch restarts, whose subscription carries on from where the
        // group got to, so it puts only what changed since in it before the search is built
        val rebuilt = IndexedProductSearch(log, productRepository, servers.searchIndex(IndexedProductSearch.SORTS), serviceLog)
        val chair = create("CHAIR-1", "Office chair")
        val _ = indexed(rebuilt)

        rebuilt.buildIfNew()

        val found = rebuilt.search(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, after = null, size = 10).items
        assertEquals(setOf(lamp, chair), found.toSet())
    }

    @Test
    fun testBuildsOnlyAnIndexThatHasNotBeenBuilt() = runBlocking {
        val lamp = create("LAMP-1", "Desk lamp")
        search.buildIfNew()
        assertEquals(listOf(lamp), find(""))

        // The subscription would index this, so a start that finds the index built leaves it to that
        val _ = create("CHAIR-1", "Office chair")
        search.buildIfNew()

        assertEquals(listOf(lamp), find(""))
    }

    @Test
    fun testAnIndexWithoutAnOrderForEachLanguageIsRefused() {
        val _ = assertFailsWith<IllegalArgumentException> {
            IndexedProductSearch(log, productRepository, servers.searchIndex(setOf("en")), serviceLog)
        }
    }

    @Test
    fun testACursorIsTheProductsPlaceInTheOrder() = runBlocking {
        val lamp = create("LAMP-1", "Desk lamp")
        val chair = create("CHAIR-1", "Office chair")
        val _ = indexed(search)

        val page = search.search(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, after = null, size = 1)
        val cursor = assertNotNull(page.next)

        assertEquals(lamp, cursor.productId)
        assertEquals(listOf(chair), search.search(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, ProductCursor(cursor.rank, cursor.key, cursor.productId), size = 1).items)
    }

    @Test
    fun testNarrowsTheListByAProductsAttributesAsTheyAreNow() = runBlocking {
        val lamp = create("LAMP-1", "Desk lamp", attributes = mapOf(color to listOf("Blue"), material to listOf("Metal")))
        val chair = create("CHAIR-1", "Office chair", attributes = mapOf(color to listOf("Blue", "Red")))
        val sofa = create("SOFA-1", "Sofa", attributes = mapOf(color to listOf("Green")))
        val _ = indexed(search)

        assertEquals(listOf(lamp, chair), find("", filter = filter(color to listOf("Blue"))))
        assertEquals(listOf(chair, sofa), find("", filter = filter(color to listOf("Red", "Green"))))
        assertEquals(listOf(lamp), find("", filter = filter(color to listOf("Blue"), material to listOf("Metal"))))

        changeAttributes(sofa, mapOf(color to listOf("Blue")))
        val _ = indexed(search)

        assertEquals(listOf(lamp, chair, sofa), find("", filter = filter(color to listOf("Blue"))))
    }

    @Test
    fun testCountsEachAttributesValuesIgnoringWhatsPickedForIt() = runBlocking {
        val _ = create("LAMP-1", "Desk lamp", attributes = mapOf(color to listOf("Blue"), material to listOf("Metal")))
        val _ = create("CHAIR-1", "Office chair", attributes = mapOf(color to listOf("Red"), material to listOf("Metal")))
        val _ = create("SOFA-1", "Sofa", attributes = mapOf(color to listOf("Red"), material to listOf("Fabric")))
        val _ = indexed(search)

        assertEquals(
            mapOf(
                color to listOf(count("Red", 2), count("Blue", 1)),
                material to listOf(count("Metal", 1))
            ),
            search.countValues(ProductQuery.EVERY, filter(color to listOf("Blue")), limit = 10)
        )
    }

    private fun filter(vararg values: Pair<AttributeId, List<String>>) = ProductFilter.of(values.toMap()).unwrap()

    private fun count(value: String, count: Int) = AttributeValueCount(AttributeValue.of(value).unwrap(), count)

    /**
     * Runs [search]'s subscription until it has handled everything in the topic, or failed, and
     * waits until the index shows what it wrote. A poll can come back empty while records are
     * still on their way, so one run isn't enough. Says what the runs did between them.
     */
    private suspend fun indexed(search: IndexedProductSearch): Subscription.Run {
        var handled = 0
        do {
            val run = search.subscription.runOnce(wait = 100.milliseconds)
            handled += run.handled
            if (run.failed) {
                return Subscription.Run(handled, failed = true)
            }
        } while (search.subscription.progress().backlog > 0)
        index.refresh()
        return Subscription.Run(handled, failed = false)
    }

    private suspend fun find(
        text: String,
        language: SortLanguage = SortLanguage.ENGLISH,
        filter: ProductFilter = ProductFilter.NONE
    ): List<ProductId> =
        search.search(ProductQuery.of(text).unwrap(), filter, language, after = null, size = 50).items

    /** Saves a product with [english] as its name and [description], and [spanish] too if it's given */
    private suspend fun create(
        sku: String,
        english: String,
        spanish: String? = null,
        attributes: Map<AttributeId, List<String>> = emptyMap(),
        description: String = "A product"
    ): ProductId {
        val texts = mapOf("en" to ProductTextInput(english, description)) +
            listOfNotNull(spanish?.let { "es" to ProductTextInput(it, "Un producto") })
        val id = productRepository.newId(sku(sku))
        val created = Product.create(
            id,
            sku,
            texts,
            attributes,
            price = cents(1000),
            createdAt = at
        )
        productRepository.save(created.unwrap()).unwrap()
        return id
    }

    /** Gives the product [english] as its only name */
    private suspend fun rename(id: ProductId, english: String) {
        val product = assertNotNull(productRepository.findById(id))
        val updated = product.update(
            texts = mapOf("en" to ProductTextInput(english, "A product")),
            attributes = product.attributes.toInput(),
            price = cents(1000),
            updatedAt = at
        ).unwrap()
        productRepository.save(assertNotNull(updated)).unwrap()
    }

    /** Gives the product [attributes] in place of the ones it has */
    private suspend fun changeAttributes(id: ProductId, attributes: Map<AttributeId, List<String>>) {
        val product = assertNotNull(productRepository.findById(id))
        val updated = product.update(
            texts = product.translations.toInput(),
            attributes,
            price = cents(1000),
            updatedAt = at
        ).unwrap()
        productRepository.save(assertNotNull(updated)).unwrap()
    }

    /** A copy of the products that hasn't read any of the topic until [caughtUp], as a reader a moment behind */
    private class BehindProductRepository(private val delegate: ProductRepository) : ProductRepository by delegate {
        var caughtUp = false

        override suspend fun findById(id: ProductId): Product? = if (caughtUp) delegate.findById(id) else null
    }
}
