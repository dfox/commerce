package io.dfox.commerce.infrastructure.catalog.search

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.ProductFamilyRepository
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.infrastructure.messaging.EventConsumer
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.LogPosition
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.search.FacetCount
import io.dfox.commerce.infrastructure.search.SearchCursor
import io.dfox.commerce.infrastructure.search.SearchDocument
import io.dfox.commerce.infrastructure.search.SearchIndex
import io.dfox.commerce.infrastructure.search.SearchPage
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.catalog.search.AttributeValueCount
import io.dfox.commerce.service.catalog.search.ListingCursor
import io.dfox.commerce.service.catalog.search.ProductCursor
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.service.coVerifyCalled
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.util.Locale
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.runBlocking
import com.github.michaelbull.result.Err
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

/**
 * What the search writes into its index and asks of it. How an index matches text, orders
 * documents and counts facets is held to SearchIndexContract, which OpenSearch's index is tested
 * against.
 */
class IndexedProductSearchTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val products = mockk<EventLog<ProductEvent>>()
    private val consumer = mockk<EventConsumer<ProductEvent>>()
    private val families = mockk<EventLog<ProductFamilyEvent>>()
    private val familyConsumer = mockk<EventConsumer<ProductFamilyEvent>>()
    private val productRepository = mockk<ProductRepository>()
    private val familyRepository = mockk<ProductFamilyRepository>()
    private val index = mockk<SearchIndex>(relaxed = true)
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val spanishLocale = Locale.forLanguageTag("es")
    private val color = AttributeId.random()
    // Where each record is in the topic, which no test here reads
    private val position = mockk<LogPosition>()

    init {
        every { products.name } returns "products"
        every { products.consumer("product-search") } returns consumer
        coEvery { consumer.acknowledge(any()) } returns Unit
        coEvery { consumer.retryLater(any(), any()) } returns null
        every { families.name } returns "product-families"
        every { families.consumer("product-search-families") } returns familyConsumer
        coEvery { familyConsumer.acknowledge(any()) } returns Unit
        coEvery { familyConsumer.retryLater(any(), any()) } returns null
        coEvery { familyRepository.findByIds(emptySet()) } returns emptyMap()
        every { index.sorts } returns IndexedProductSearch.SORTS
    }

    private val search = searchOn(index)

    private fun searchOn(index: SearchIndex) =
        IndexedProductSearch(
            products,
            families,
            productRepository,
            familyRepository,
            index,
            serviceLog
        )

    /** A new product named [english], and [spanish] too if it's given, as its first event leaves it */
    private fun product(
        sku: String,
        english: String,
        spanish: String? = null,
        attributes: Map<AttributeId, List<String>> = emptyMap()
    ): Pair<ProductEvent, Product> {
        val texts = mapOf(
            "en" to ProductTextInput(english, "A product")
        ) + listOfNotNull(
            spanish?.let { "es" to ProductTextInput(it, "Un producto") }
        )

        val created = Product.create(
            id = ProductId.random(),
            sku,
            texts,
            attributes,
            price = cents(1000),
            createdAt = at
        ).unwrap()

        return created to Product.applyCreate(created)
    }

    /** [product] given [english] as its only name, at its next version */
    private fun renamed(
        product: Product,
        english: String
    ): Pair<ProductEvent, Product> {
        val event = checkNotNull(
            product.update(
                translations = mapOf(
                    "en" to ProductTextInput(english, "A product")
                ),
                attributes = product.attributes.toInput(),
                price = cents(1000),
                updatedAt = at
            ).unwrap()
        )
        return event to product.applyEvent(event)
    }

    /** [event] as the products topic hands it over */
    private fun recordOf(event: ProductEvent) =
        LogRecord("products", position, event.productId.toString(), Ok(event), correlationId = null)

    /** Hands [events] to the search's subscription, as the products topic would, and says what it wrote to the index */
    private suspend fun indexed(vararg events: ProductEvent): List<SearchDocument> {
        val written = mutableListOf<SearchDocument>()
        coEvery { index.put(capture(written)) } returns true
        val records = events.map(::recordOf)
        coEvery { consumer.poll(any(), any()) } returns listOf(records)
        val _ = search.subscription.runOnce()
        return written
    }

    @Test
    fun `a product is written as a document found by its SKU and its names and descriptions in each language with its values as facets`() = runBlocking {
        val (created, lamp) = product(
            sku = "LAMP-1",
            english = "Desk lamp",
            spanish = "Lámpara",
            attributes = mapOf(color to listOf("Blue"))
        )

        coEvery { productRepository.findById(lamp.id) } returns lamp

        val document = indexed(created).single()

        assertEquals(lamp.id.toString(), document.id)
        assertEquals(mapOf("product" to 0L), document.versions)
        assertEquals(listOf("LAMP-1"), document.keywords)
        assertEquals(mapOf(Locale.ENGLISH to listOf("Desk lamp"), spanishLocale to listOf("Lámpara")), document.text)
        assertEquals(mapOf(Locale.ENGLISH to listOf("A product"), spanishLocale to listOf("Un producto")), document.body)
        assertEquals(mapOf(color.toString() to setOf("Blue")), document.facets)
        assertEquals(IndexedProductSearch.SORTS, document.sortKeys.keys)
    }

    @Test
    fun `each language's order is by name ignoring case and accents then by SKU`() = runBlocking {
        val products = listOf(
            product("S-1", "lamp shade"),
            product("L-2", "Lámpara"),
            product("L-1", "Lamp"),
            product("L-0", "Lamp")
        )
        products.forEach { (_, product) ->
            coEvery { productRepository.findById(product.id) } returns product
        }

        val documents = indexed(*products.map { it.first }.toTypedArray())

        val english = SortLanguage.ENGLISH.locale.toLanguageTag()

        assertEquals(
            listOf("L-0", "L-1", "S-1", "L-2"),
            documents
                .sortedBy { it.sortKeys.getValue(english) }
                .map { it.keywords.single() }
        )
    }

    @Test
    fun `a product with no name in a language is ordered there by its default name`() = runBlocking {
        val products = listOf(product("A-1", "Apple", spanish = "Manzana"), product("C-1", "Cherry"))
        products.forEach { (_, product) -> coEvery { productRepository.findById(product.id) } returns product }

        val documents = indexed(*products.map { it.first }.toTypedArray())

        val spanish = SortLanguage.SPANISH.locale.toLanguageTag()
        assertEquals(listOf("C-1", "A-1"), documents.sortedBy { it.sortKeys.getValue(spanish) }.map { it.keywords.single() })
    }

    @Test
    fun `an event is written as the product is now so an earlier one can't undo a later one`() = runBlocking {
        val (created, lamp) = product("LAMP-1", "Desk lamp")
        val (_, floorLamp) = renamed(lamp, "Floor lamp")
        coEvery { productRepository.findById(lamp.id) } returns floorLamp

        val document = indexed(created).single()

        assertEquals(mapOf("product" to 1L), document.versions)
        assertEquals(mapOf(Locale.ENGLISH to listOf("Floor lamp")), document.text)
    }

    @Test
    fun `an event the copy does not have yet is reported and tried again`() = runBlocking {
        val (_, lamp) = product("LAMP-1", "Desk lamp")
        val (rename, _) = renamed(lamp, "Floor lamp")
        // The copy hasn't read the rename yet
        coEvery { productRepository.findById(lamp.id) } returns lamp

        assertEquals(emptyList(), indexed(rename))
        coVerifyCalled { serviceLog.recordError(ProductCopyBehind(lamp.id, 1)) }
        coVerifyCalled { consumer.retryLater(recordOf(rename), ProductCopyBehind(lamp.id, 1).toString()) }
    }

    @Test
    fun `searching asks the index in the language's order with the picked values and gives its page as products`() = runBlocking {
        val lamp = ProductId.random()
        val chair = ProductId.random()

        val after = ProductCursor(
            rank = 2,
            key = "desk lamp",
            productId = ProductId.random()
        )

        val filter = ProductFilter.of(mapOf(
            color to listOf("Blue")
        )).unwrap()

        coEvery {
            index.find(
                text = "lamp",
                sort = SortLanguage.SPANISH.locale.toLanguageTag(),
                after = SearchCursor(2, "desk lamp", after.productId.toString()),
                limit = 2,
                filters = mapOf(color.toString() to setOf("Blue"))
            )
        } returns SearchPage(
            ids = listOf(lamp.toString(), chair.toString()),
            next = SearchCursor(2, "office chair", chair.toString())
        )

        val page = search.search(
            query = ProductQuery.of("lamp").unwrap(),
            filter,
            language = SortLanguage.SPANISH,
            after,
            size = 2
        )

        assertEquals(Page(listOf(lamp, chair), ProductCursor(2, "office chair", chair)), page)

        coVerifyCalled {
            index.find(
                text = "lamp",
                sort = SortLanguage.SPANISH.locale.toLanguageTag(),
                after = SearchCursor(2, "desk lamp", after.productId.toString()),
                limit = 2,
                filters = mapOf(color.toString() to setOf("Blue"))
            )
        }
    }

    // A family named Lead, of the black lead it lists, which has joined it
    private val black = VariantValues.parse(mapOf(color to "Black")).unwrap()
    private val blackCreated = product("LEAD-BLK", "Lead, Black")
    private val blackLead = blackCreated.second
    private val newFamily = ProductFamily.applyCreate(
        ProductFamily.create(ProductFamilyId.random(), mapOf("en" to ProductTextInput("Dog Lead", "For dogs")), listOf(color), at).unwrap()
    )
    private val listed = checkNotNull(newFamily.addProduct(blackLead.id, black, at).unwrap())
    private val family = newFamily.applyEvent(listed)
    private val joined = checkNotNull(blackLead.joinFamily(family.id, black, at).unwrap())
    private val familyLead = blackLead.applyEvent(joined)

    /** Hands [event] to the search's subscription to families, and says what it wrote to the index */
    private suspend fun indexedFamily(event: ProductFamilyEvent): List<SearchDocument> {
        val written = mutableListOf<Collection<SearchDocument>>()
        coEvery { index.putAll(capture(written)) } returns emptySet()
        coEvery { familyConsumer.poll(any(), any()) } returns listOf(listOf(familyRecordOf(event)))
        val _ = search.familySubscription.runOnce()
        return written.flatten()
    }

    private fun familyRecordOf(event: ProductFamilyEvent) =
        LogRecord("product-families", position, event.familyId.toString(), Ok(event), correlationId = null)

    @Test
    fun `a product in no family is a group of its own listed by its name`() = runBlocking {
        coEvery { productRepository.findById(blackLead.id) } returns blackLead

        val document = indexed(blackCreated.first).single()

        assertEquals(blackLead.id.toString(), document.group)
        assertEquals(document.sortKeys["en"], document.sortKeys["listing-en"])
    }

    @Test
    fun `a product that joined a family is in its group found and listed by the family's name`() = runBlocking {
        coEvery { productRepository.findById(blackLead.id) } returns familyLead
        coEvery { familyRepository.findById(family.id) } returns family

        val document = indexed(joined).single()

        assertEquals(family.id.toString(), document.group)
        // The product's version and the family's, named by its ID, which are both 1
        assertEquals(mapOf("product" to 1L, "family:${family.id}" to 1L), document.versions)
        assertEquals(mapOf(Locale.ENGLISH to listOf("Lead, Black", "Dog Lead")), document.text)
        assertEquals(mapOf(Locale.ENGLISH to listOf("A product", "For dogs")), document.body)
        assertEquals("lead, black\u0001LEAD-BLK", document.sortKeys["en"])
        assertEquals("dog lead\u0001${family.id}", document.sortKeys["listing-en"])
        assertEquals(mapOf(color.toString() to setOf("Black")), document.facets)
    }

    @Test
    fun `a product that joined is tried again until the family's copy lists it`() = runBlocking {
        coEvery { productRepository.findById(blackLead.id) } returns familyLead
        coEvery { familyRepository.findById(family.id) } returns newFamily

        assertEquals(emptyList(), indexed(joined))
        coVerifyCalled { serviceLog.recordError(ProductFamilyCopyBehind(family.id)) }
        coVerifyCalled { consumer.retryLater(recordOf(joined), ProductFamilyCopyBehind(family.id).toString()) }
    }

    @Test
    fun `a family's change writes its products again`() = runBlocking {
        val rename = checkNotNull(family.updateText(mapOf("en" to ProductTextInput("Rope Lead", "For dogs")), at).unwrap())
        coEvery { familyRepository.findById(family.id) } returns family.applyEvent(rename)
        coEvery { productRepository.findByIds(setOf(blackLead.id)) } returns mapOf(blackLead.id to familyLead)

        val document = indexedFamily(rename).single()

        assertEquals(mapOf("product" to 1L, "family:${family.id}" to 2L), document.versions)
        assertEquals("rope lead\u0001${family.id}", document.sortKeys["listing-en"])
    }

    @Test
    fun `a product that has not joined yet is left for when it does`() = runBlocking {
        coEvery { familyRepository.findById(family.id) } returns family
        coEvery { productRepository.findByIds(setOf(blackLead.id)) } returns mapOf(blackLead.id to blackLead)

        assertEquals(emptyList(), indexedFamily(listed))
    }

    @Test
    fun `a product's write that the search refuses as behind is tried again`() = runBlocking {
        coEvery { productRepository.findById(familyLead.id) } returns familyLead
        coEvery { familyRepository.findById(family.id) } returns family
        coEvery { index.put(any()) } returns false
        coEvery { consumer.poll(any(), any()) } returns listOf(listOf(recordOf(joined)))

        val _ = search.subscription.runOnce()

        coVerifyCalled { consumer.retryLater(recordOf(joined), SearchWriteBehind(setOf(familyLead.id)).toString()) }
    }

    @Test
    fun `a family's write that the search refuses as behind is tried again`() = runBlocking {
        coEvery { familyRepository.findById(family.id) } returns family
        coEvery { productRepository.findByIds(setOf(blackLead.id)) } returns mapOf(blackLead.id to familyLead)
        coEvery { index.putAll(any()) } returns setOf(familyLead.id.toString())
        coEvery { familyConsumer.poll(any(), any()) } returns listOf(listOf(familyRecordOf(listed)))

        val _ = search.familySubscription.runOnce()

        coVerifyCalled { familyConsumer.retryLater(familyRecordOf(listed), SearchWriteBehind(setOf(familyLead.id)).toString()) }
    }

    @Test
    fun `a family's event the copy does not have yet is tried again`() = runBlocking {
        coEvery { familyRepository.findById(family.id) } returns newFamily

        assertEquals(emptyList(), indexedFamily(listed))
        coVerifyCalled { familyConsumer.retryLater(familyRecordOf(listed), ProductFamilyCopyBehind(family.id).toString()) }
    }

    @Test
    fun `a rebuild writes a family's products in its group`() = runBlocking {
        every { products.readAll(emptyList(), any()) } returns listOf(recordOf(blackCreated.first)).asFlow()
        coEvery { productRepository.findByIds(setOf(blackLead.id)) } returns mapOf(blackLead.id to familyLead)
        coEvery { familyRepository.findByIds(setOf(family.id)) } returns mapOf(family.id to family)
        val written = slot<Collection<SearchDocument>>()
        coEvery { index.putAll(capture(written)) } returns emptySet()

        val _ = search.rebuild()

        assertEquals(family.id.toString(), written.captured.single().group)
    }

    @Test
    fun `searching listings asks for one of each group in their order`() = runBlocking {
        val after = ListingCursor(rank = 2, key = "dog lead", listingId = family.id.value)
        val filter = ProductFilter.of(mapOf(color to listOf("Black"))).unwrap()
        coEvery {
            index.find(
                text = "lead",
                sort = "listing-es",
                after = SearchCursor(2, "dog lead", family.id.toString()),
                limit = 2,
                filters = mapOf(color.toString() to setOf("Black")),
                grouped = true
            )
        } returns SearchPage(listOf(blackLead.id.toString()), next = SearchCursor(1, "rope", family.id.toString()))

        val page = search.searchListings(
            ProductQuery.of("lead").unwrap(),
            filter,
            SortLanguage.SPANISH,
            after,
            size = 2
        )

        assertEquals(Page(listOf(blackLead.id), ListingCursor(1, "rope", family.id.value)), page)
    }

    @Test
    fun `counting values names each facet's attribute`() = runBlocking {
        coEvery { index.countFacets(ProductQuery.EVERY.text, emptyMap(), limit = 10) } returns mapOf(color.toString() to listOf(FacetCount("Red", 2), FacetCount("Blue", 1)))

        val counts = search.countValues(ProductQuery.EVERY, ProductFilter.NONE, limit = 10)

        assertEquals(
            mapOf(color to listOf(AttributeValueCount(AttributeValue.of("Red").unwrap(), 2), AttributeValueCount(AttributeValue.of("Blue").unwrap(), 1))),
            counts
        )
    }

    @Test
    fun `a rebuild writes every created product as it is now and marks the index built`() = runBlocking {
        val (lampCreated, lamp) = product("LAMP-1", "Desk lamp")
        val (chairCreated, chair) = product("CHAIR-1", "Office chair")
        val (rename, armchair) = renamed(chair, "Armchair")
        every { products.readAll(emptyList(), any()) } returns listOf(lampCreated, chairCreated, rename).map(::recordOf).asFlow()
        coEvery { productRepository.findByIds(setOf(lamp.id, chair.id)) } returns mapOf(lamp.id to lamp, chair.id to armchair)
        val written = slot<Collection<SearchDocument>>()
        coEvery { index.putAll(capture(written)) } returns emptySet()

        assertEquals(2, search.rebuild())

        assertEquals(
            setOf(mapOf(Locale.ENGLISH to listOf("Desk lamp")), mapOf(Locale.ENGLISH to listOf("Armchair"))),
            written.captured.map { it.text }.toSet()
        )
        coVerifyCalled { index.markBuilt() }
        coVerifyCalled { index.refresh() }
    }

    @Test
    fun `a rebuild writes a batch at a time`() = runBlocking {
        val created = (1..150).map { product("SKU-%03d".format(it), "Product %03d".format(it)) }
        every { products.readAll(emptyList(), any()) } returns created.map { (event, _) -> recordOf(event) }.asFlow()
        coEvery { productRepository.findByIds(any()) } answers {
            val ids = firstArg<Set<ProductId>>()
            created.map { it.second }.filter { it.id in ids }.associateBy { it.id }
        }
        val batches = mutableListOf<Collection<SearchDocument>>()
        coEvery { index.putAll(capture(batches)) } returns emptySet()

        assertEquals(150, search.rebuild())

        assertEquals(listOf(100, 50), batches.map { it.size })
    }

    @Test
    fun `a rebuild of a product with no copy is a bug`() = runBlocking {
        val (created, _) = product("LAMP-1", "Desk lamp")
        every { products.readAll(emptyList(), any()) } returns listOf(recordOf(created)).asFlow()
        coEvery { productRepository.findByIds(setOf(created.productId)) } returns emptyMap()

        val _ = assertFailsWith<IllegalStateException> { search.rebuild() }
    }

    @Test
    fun `builds only an index that has not been built`() = runBlocking {
        coEvery { index.isBuilt() } returns true

        search.buildIfNew()

        coVerifyCalled(times = 0) { index.markBuilt() }

        coEvery { index.isBuilt() } returns false
        every { products.readAll(emptyList(), any()) } returns emptyList<LogRecord<ProductEvent>>().asFlow()

        search.buildIfNew()

        coVerifyCalled { index.markBuilt() }
    }

    @Test
    fun `an index without an order for each language is refused`() {
        val english = mockk<SearchIndex>()
        every { english.sorts } returns setOf("en")

        val _ = assertFailsWith<IllegalArgumentException> { searchOn(english) }
    }

    @Test
    fun `an event for a product the copy does not have at all is tried again`() = runBlocking {
        val (created, lamp) = product("LAMP-1", "Desk lamp")
        coEvery { productRepository.findById(lamp.id) } returns null

        assertEquals(emptyList(), indexed(created))
        coVerifyCalled { serviceLog.recordError(ProductCopyBehind(lamp.id, 0)) }
    }

    @Test
    fun `a product that joined a family the copy does not have yet is tried again`() = runBlocking {
        coEvery { productRepository.findById(blackLead.id) } returns familyLead
        coEvery { familyRepository.findById(family.id) } returns null

        assertEquals(emptyList(), indexed(joined))
        coVerifyCalled { serviceLog.recordError(ProductFamilyCopyBehind(family.id)) }
    }

    @Test
    fun `an event for a family the copy does not have at all is tried again`() = runBlocking {
        coEvery { familyRepository.findById(family.id) } returns null

        assertEquals(emptyList(), indexedFamily(listed))
        coVerifyCalled { serviceLog.recordError(ProductFamilyCopyBehind(family.id)) }
    }

    @Test
    fun `a rebuild that meets a record it can't read is a bug`() = runBlocking {
        val unreadable = LogRecord<ProductEvent>("products", position, "key", Err(EventDecodeFailed("Unknown event")), correlationId = null)
        every { products.readAll(emptyList(), any()) } returns listOf(unreadable).asFlow()

        val error = assertFailsWith<IllegalStateException> { search.rebuild() }

        assertEquals("products $position can't be read: Unknown event", error.message)
    }

    @Test
    fun `a value the index counts that no product could have is a bug`() = runBlocking {
        coEvery { index.countFacets(ProductQuery.EVERY.text, emptyMap(), limit = 10) } returns mapOf(color.toString() to listOf(FacetCount(" ", 2)))

        val _ = assertFailsWith<IllegalStateException> { search.countValues(ProductQuery.EVERY, ProductFilter.NONE, limit = 10) }
    }
}
