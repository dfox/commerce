package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.catalog.family.DuplicateVariant
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.ProductFamilyRepository
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.family.VariantValuesMissing
import io.dfox.commerce.service.backoffice.AdminServiceError.FamilyRefused
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.domain.catalog.attribute.AttributeVersionConflict
import io.dfox.commerce.domain.catalog.photo.PhotoStore
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.dfox.commerce.domain.catalog.product.PhotoNotOnProduct
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductChange.PriceChanged
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductNotFound
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.product.newProduct
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.inventory.InvalidStockQuantity
import io.dfox.commerce.domain.inventory.StockLevel
import io.dfox.commerce.domain.inventory.StockShortage
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.SubscriptionMonitor
import io.dfox.commerce.service.backoffice.AdminServiceError.AttributeRefused
import io.dfox.commerce.service.backoffice.AdminServiceError.AttributesNotFound
import io.dfox.commerce.service.backoffice.AdminServiceError.InsufficientStock
import io.dfox.commerce.service.backoffice.AdminServiceError.InvalidProduct
import io.dfox.commerce.service.backoffice.AdminServiceError.InventoryRefused
import io.dfox.commerce.service.backoffice.AdminServiceError.PhotosNotFound
import io.dfox.commerce.service.backoffice.AdminServiceError.ProductRefused
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.ProductSearch
import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.service.reporting.ProductSalesReport
import io.dfox.commerce.service.reporting.SalesSummary
import io.dfox.commerce.service.reporting.SoldProduct
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.Negative
import io.dfox.commerce.validation.PatternMismatch
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import java.math.BigDecimal
import io.dfox.commerce.domain.catalog.attribute.AttributeAlreadyExists
import io.dfox.commerce.domain.catalog.attribute.AttributeNotFound
import io.dfox.commerce.domain.catalog.attribute.AttributeCursor
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderCursor
import io.dfox.commerce.service.backoffice.AdminServiceError.InvalidAttribute
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import io.dfox.commerce.domain.inventory.InsufficientStock as RepositoryInsufficientStock

class AdminServiceTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val productRepository = mockk<ProductRepository>()
    private val productFamilyRepository = mockk<ProductFamilyRepository>()
    private val attributeRepository = mockk<AttributeRepository>()
    private val productSearch = mockk<ProductSearch>()
    private val inventory = mockk<Inventory>()
    private val orderRepository = mockk<OrderRepository>()
    private val productSales = mockk<ProductSalesReport>()
    private val subscriptions = mockk<SubscriptionMonitor>()
    private val photoStore = mockk<PhotoStore>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val service = AdminService(
        productRepository,
        productFamilyRepository,
        attributeRepository,
        productSearch,
        inventory,
        orderRepository,
        productSales,
        subscriptions,
        photoStore,
        serviceLog
    ) { at }

    // Version 0, at $10.00, with 10 on hand and 3 of them held
    private val lamp = newProduct(ProductId.random(), "Lamp")
    private val id = lamp.id
    private val color = Attribute.applyCreate(Attribute.create(AttributeId.random(), mapOf("en" to "Color"), at).unwrap())

    // Every event each repository saved, in order
    private val productSaves = mutableListOf<ProductEvent>()
    private val attributeSaves = mutableListOf<AttributeEvent>()

    init {
        coEvery { productRepository.findById(any()) } returns null
        coEvery { productRepository.findById(id) } returns lamp
        coEvery { productRepository.save(capture(productSaves)) } returns Ok(Unit)
        coEvery { attributeRepository.save(capture(attributeSaves)) } returns Ok(Unit)
        coEvery { attributeRepository.findByIds(any()) } answers {
            firstArg<Set<AttributeId>>().filter { it == color.id }.associateWith { color }
        }
        stock(id to StockLevel(10, 3))
    }

    /** Inventory has [levels] of each product at [at], and none of any other */
    private fun stock(vararg levels: Pair<ProductId, StockLevel>) {
        val byProduct = levels.toMap()
        coEvery { inventory.findStock(any(), at) } answers {
            firstArg<Set<ProductId>>().associateWith { productId -> byProduct[productId] ?: StockLevel(0, 0) }
        }
    }

    /** The product at the next version, as the repository then has it */
    private fun stored(product: Product, event: ProductEvent?): Product {
        val changed = product.applyEvent(checkNotNull(event))
        coEvery { productRepository.findById(product.id) } returns changed
        return changed
    }

    private fun texts(name: String) = ProductTranslations.default(name, "A product").unwrap().toInput()

    /** The event that creates a product as SKU-1, with [attributes], at $19.99 */
    private fun creating(newId: ProductId, attributes: Map<AttributeId, List<String>> = emptyMap()) =
        Product.create(
            newId,
            sku = "SKU-1",
            texts = texts("Lamp"),
            attributes = attributes,
            price = cents(1999),
            createdAt = at
        ).unwrap()

    @Test
    fun `find product finds one with its stock and reports an unknown one`() = runBlocking {
        val unknown = ProductId.random()

        assertEquals(AdminProductView(lamp, StockLevel(10, 3), emptyMap()), service.findProduct(id).unwrap())
        assertEquals(ProductRefused(ProductNotFound(unknown)), service.findProduct(unknown).getError())
        coVerifyCalled { serviceLog.recordError(ProductRefused(ProductNotFound(unknown))) }
    }

    @Test
    fun `find products gives what the search found with stock and zero for no stock`() = runBlocking {
        val unstocked = newProduct(ProductId.random(), "Unstocked")
        coEvery { productRepository.findByIds(setOf(id, unstocked.id)) } returns mapOf(id to lamp, unstocked.id to unstocked)
        coEvery { productSearch.search(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, null, Page.SIZE) } returns
            Page(listOf(id, unstocked.id), next = null)

        val products = service.findProducts(SortLanguage.ENGLISH).items

        assertEquals(listOf(id, unstocked.id), products.map { it.product.id })
        assertEquals(listOf(StockLevel(10, 3), StockLevel(0, 0)), products.map { it.stock })
    }

    @Test
    fun `find products asks the search in the reader's language without narrowing`() = runBlocking {
        val query = ProductQuery.of("lamp").unwrap()
        coEvery { productRepository.findByIds(emptySet()) } returns emptyMap()
        coEvery { productSearch.search(query, ProductFilter.NONE, SortLanguage.SPANISH, null, Page.SIZE) } returns Page(emptyList(), next = null)

        val _ = service.findProducts(SortLanguage.SPANISH, query)

        coVerifyCalled { productSearch.search(query, ProductFilter.NONE, SortLanguage.SPANISH, null, Page.SIZE) }
    }

    @Test
    fun `find products leaves out a product the search has but the catalog does not`() = runBlocking {
        val gone = ProductId.random()
        coEvery { productRepository.findByIds(setOf(gone, id)) } returns mapOf(id to lamp)
        coEvery { productSearch.search(ProductQuery.EVERY, ProductFilter.NONE, SortLanguage.ENGLISH, null, Page.SIZE) } returns
            Page(listOf(gone, id), next = null)

        assertEquals(listOf(id), service.findProducts(SortLanguage.ENGLISH).items.map { it.product.id })
    }

    @Test
    fun `create product saves it with the ID the catalog gives`() = runBlocking {
        val newId = ProductId.random()
        every { productRepository.newId(sku("SKU-1")) } returns newId

        val created = service.createProduct(sku = "SKU-1", texts = texts("Lamp"), attributes = emptyMap(), price = cents(1999)).unwrap()

        assertEquals(newId, created.product.id)
        assertEquals(0, created.product.version)
        assertEquals(Money.usd(1999).unwrap(), created.product.price)
        assertEquals(StockLevel(0, 0), created.stock)
        assertEquals(listOf<ProductEvent>(creating(newId)), productSaves)
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun `create product reports every problem and saves nothing`() = runBlocking {
        val error = InvalidProduct(listOf(FieldInvalid("sku", PatternMismatch("\\S+", "")), FieldInvalid("price", Negative(BigDecimal("-0.01")))))

        assertEquals(error, service.createProduct(sku = "", texts = texts("Lamp"), attributes = emptyMap(), price = cents(-1)).getError())
        coVerifyCalled { serviceLog.recordError(error) }
        coVerifyCalled(times = 0) { productRepository.save(any()) }
    }

    @Test
    fun `create product reports duplicate SKU`() = runBlocking {
        val newId = ProductId.random()
        every { productRepository.newId(sku("SKU-1")) } returns newId
        coEvery { productRepository.save(creating(newId)) } returns Err(DuplicateSku(sku("SKU-1")))

        assertEquals(
            ProductRefused(DuplicateSku(sku("SKU-1"))),
            service.createProduct(sku = "SKU-1", texts = texts("Lamp"), attributes = emptyMap(), price = cents(1999)).getError()
        )
    }

    @Test
    fun `create product names the attributes it has values for`() = runBlocking {
        val newId = ProductId.random()
        every { productRepository.newId(sku("SKU-1")) } returns newId

        val created = service.createProduct(
            sku = "SKU-1",
            texts = texts("Lamp"),
            attributes = mapOf(color.id to listOf("Blue")),
            price = cents(1999)
        ).unwrap()

        assertEquals(setOf(AttributeValue.of("Blue").unwrap()), created.product.attributes.byAttribute[color.id])
        assertEquals(mapOf(color.id to color), created.attributes)
        assertEquals(listOf<ProductEvent>(creating(newId, attributes = mapOf(color.id to listOf("Blue")))), productSaves)
    }

    @Test
    fun `create product refuses an attribute that does not exist and saves nothing`() = runBlocking {
        every { productRepository.newId(sku("SKU-1")) } returns ProductId.random()
        val unknown = AttributeId.random()

        assertEquals(
            AttributesNotFound(setOf(unknown)),
            service.createProduct(sku = "SKU-1", texts = texts("Lamp"), attributes = mapOf(unknown to listOf("Blue")), price = cents(1999)).getError()
        )
        coVerifyCalled(times = 0) { productRepository.save(any()) }
    }

    @Test
    fun `adding an uploaded photo saves it after the others`() = runBlocking {
        val first = PhotoId.random()
        val second = PhotoId.random()
        val withFirst = stored(lamp, lamp.addPhoto(first, at).unwrap())
        coEvery { photoStore.contains(second) } returns true

        val added = service.addPhoto(id, version = 1, second).unwrap()

        assertEquals(listOf(first, second), added.product.photos)
        assertEquals(StockLevel(10, 3), added.stock)
        assertEquals(listOf<ProductEvent>(withFirst.addPhoto(second, at).unwrap()), productSaves)
    }

    @Test
    fun `a photo that was never uploaded cannot be added`() = runBlocking {
        val missing = PhotoId.random()
        coEvery { photoStore.contains(missing) } returns false

        assertEquals(PhotosNotFound(setOf(missing)), service.addPhoto(id, version = 0, missing).getError())
        coVerifyCalled { serviceLog.recordError(PhotosNotFound(setOf(missing))) }
        coVerifyCalled(times = 0) { productRepository.save(any()) }
    }

    @Test
    fun `a photo change from a stale version is refused`() = runBlocking {
        val photo = PhotoId.random()
        val _ = stored(lamp, lamp.addPhoto(photo, at).unwrap())

        assertEquals(ProductRefused(ProductVersionConflict(id, 1, 1)), service.removePhoto(id, version = 0, photo).getError())
        coVerifyCalled(times = 0) { productRepository.save(any()) }
    }

    @Test
    fun `removing and reordering photos saves the change`() = runBlocking {
        val first = PhotoId.random()
        val second = PhotoId.random()
        val withFirst = lamp.applyEvent(lamp.addPhoto(first, at).unwrap())
        val withBoth = stored(withFirst, withFirst.addPhoto(second, at).unwrap())

        val removed = service.removePhoto(id, version = 2, first).unwrap()
        assertEquals(listOf(second), removed.product.photos)

        val reordered = service.reorderPhotos(id, version = 2, listOf(second, first)).unwrap()
        assertEquals(listOf(second, first), reordered.product.photos)

        assertEquals(
            listOf<ProductEvent>(withBoth.removePhoto(first, at).unwrap(), checkNotNull(withBoth.reorderPhotos(listOf(second, first), at).unwrap())),
            productSaves
        )
    }

    @Test
    fun `reordering into the same order saves nothing`() = runBlocking {
        val photo = PhotoId.random()
        val withPhoto = stored(lamp, lamp.addPhoto(photo, at).unwrap())

        assertEquals(withPhoto, service.reorderPhotos(id, version = 1, listOf(photo)).unwrap().product)
        coVerifyCalled(times = 0) { productRepository.save(any()) }
    }

    @Test
    fun `a photo change the product refuses is passed on`() = runBlocking {
        val missing = PhotoId.random()

        assertEquals(ProductRefused(PhotoNotOnProduct(id, missing)), service.removePhoto(id, version = 0, missing).getError())
    }

    @Test
    fun `update product saves the change`() = runBlocking {
        val updated = service.updateProduct(id, version = 0, texts = texts("Desk Lamp"), attributes = emptyMap(), price = cents(2500)).unwrap()

        assertEquals(1, updated.product.version)
        assertEquals("Desk Lamp", updated.product.name)
        assertEquals(StockLevel(10, 3), updated.stock)
        assertEquals(listOf<ProductEvent>(checkNotNull(lamp.update(texts("Desk Lamp"), emptyMap(), cents(2500), at).unwrap())), productSaves)
    }

    // The family of the lamp, which is Blue in it, and a Red one
    private val newFamily = ProductFamily.applyCreate(
        ProductFamily.create(ProductFamilyId.random(), texts("Lamps"), listOf(color.id), at).unwrap()
    )
    private val redId = ProductId.random()
    private val family = listOf(id to "Blue", redId to "Red").fold(newFamily) { current, (product, value) ->
        current.applyEvent(checkNotNull(current.addProduct(product, valuesOf(value), at).unwrap()))
    }

    private fun valuesOf(value: String) = VariantValues.parse(mapOf(color.id to value)).unwrap()

    /** The lamp in its family at version 1, as the repositories then have them, with each save of either in the list */
    private fun lampInFamily(): Pair<Product, MutableList<Any>> {
        val saves = mutableListOf<Any>()
        coEvery { productFamilyRepository.findById(family.id) } returns family
        coEvery { productFamilyRepository.save(any()) } answers {
            saves += firstArg<ProductFamilyEvent>()
            Ok(Unit)
        }
        coEvery { productRepository.save(any()) } answers {
            saves += firstArg<ProductEvent>()
            Ok(Unit)
        }
        return stored(lamp, lamp.joinFamily(family.id, valuesOf("Blue"), at).unwrap()) to saves
    }

    private suspend fun updateAttributes(product: Product, values: List<String>) =
        service.updateProduct(
            id,
            version = product.version,
            texts = product.translations.toInput(),
            attributes = mapOf(color.id to values),
            price = cents(1500)
        )

    @Test
    fun `a variants new values are saved on its family first`() = runBlocking {
        val (product, saves) = lampInFamily()

        val _ = updateAttributes(product, listOf("Navy")).unwrap()

        assertEquals(
            listOf<Any>(
                checkNotNull(family.changeValues(id, valuesOf("Navy"), at).unwrap()),
                checkNotNull(product.update(product.translations.toInput(), mapOf(color.id to listOf("Navy")), cents(1500), at).unwrap())
            ),
            saves
        )
    }

    @Test
    fun `a variant that keeps its values leaves its family alone`() = runBlocking {
        val (product, saves) = lampInFamily()

        val _ = updateAttributes(product, listOf("Blue")).unwrap()

        assertEquals(1, saves.size)
    }

    @Test
    fun `a variant cannot take another's values or go without`() = runBlocking {
        val (product, saves) = lampInFamily()

        assertEquals(
            FamilyRefused(DuplicateVariant(family.id, redId, valuesOf("Red"))),
            updateAttributes(product, listOf("Red")).getError()
        )
        assertEquals(
            FamilyRefused(VariantValuesMissing(family.id, id, setOf(color.id))),
            updateAttributes(product, listOf("Blue", "Navy")).getError()
        )
        assertEquals(emptyList(), saves)
    }

    @Test
    fun `update product that changes nothing saves nothing`() = runBlocking {
        val updated = service.updateProduct(id, version = 0, texts = lamp.translations.toInput(), attributes = emptyMap(), price = cents(1000)).unwrap()

        assertEquals(lamp, updated.product)
        coVerifyCalled(times = 0) { productRepository.save(any()) }
    }

    @Test
    fun `update product reports unknown product`() = runBlocking {
        val unknown = ProductId.random()

        assertEquals(
            ProductRefused(ProductNotFound(unknown)),
            service.updateProduct(unknown, version = 0, texts = texts("Lamp"), attributes = emptyMap(), price = cents(1)).getError()
        )
    }

    @Test
    fun `update product rejects a stale version before invalid values`() = runBlocking {
        val _ = stored(lamp, lamp.update(texts("Newer"), emptyMap(), cents(1), at).unwrap())

        assertEquals(
            ProductRefused(ProductVersionConflict(id, 1, 1)),
            service.updateProduct(id, version = 0, texts = texts("Stale"), attributes = emptyMap(), price = cents(-1)).getError()
        )
        coVerifyCalled(times = 0) { productRepository.save(any()) }
    }

    @Test
    fun `update product reports a change saved after its check`() = runBlocking {
        val conflict = ProductVersionConflict(id, 1, 1)
        coEvery { productRepository.save(checkNotNull(lamp.update(texts("Stale"), emptyMap(), cents(2), at).unwrap())) } returns Err(conflict)

        assertEquals(
            ProductRefused(conflict),
            service.updateProduct(id, version = 0, texts = texts("Stale"), attributes = emptyMap(), price = cents(2)).getError()
        )
        coVerifyCalled { serviceLog.recordError(ProductRefused(conflict)) }
    }

    @Test
    fun `update product refuses an attribute that does not exist`() = runBlocking {
        val unknown = AttributeId.random()

        assertEquals(
            AttributesNotFound(setOf(unknown)),
            service.updateProduct(id, version = 0, texts = lamp.translations.toInput(), attributes = mapOf(unknown to listOf("Blue")), price = cents(1000)).getError()
        )
        coVerifyCalled(times = 0) { productRepository.save(any()) }
    }

    @Test
    fun `receive stock gives the stock afterwards`() = runBlocking {
        coEvery { inventory.receive(id, 5, at) } returns Ok(Unit)
        stock(id to StockLevel(15, 3))

        assertEquals(StockLevel(15, 3), service.receiveStock(id, 5).unwrap().stock)
        coVerifyCalled { inventory.receive(id, 5, at) }
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun `remove stock gives the stock afterwards`() = runBlocking {
        coEvery { inventory.remove(id, 3, at) } returns Ok(Unit)
        stock(id to StockLevel(7, 3))

        assertEquals(StockLevel(7, 3), service.removeStock(id, 3).unwrap().stock)
    }

    @Test
    fun `stock changes report unknown product and change nothing`() = runBlocking {
        val unknown = ProductId.random()

        assertEquals(ProductRefused(ProductNotFound(unknown)), service.receiveStock(unknown, 5).getError())
        assertEquals(ProductRefused(ProductNotFound(unknown)), service.removeStock(unknown, 5).getError())
        coVerifyCalled(times = 0) { inventory.receive(any(), any(), any()) }
        coVerifyCalled(times = 0) { inventory.remove(any(), any(), any()) }
    }

    @Test
    fun `a stock change inventory refuses is passed on and reported`() = runBlocking {
        coEvery { inventory.receive(id, 0, at) } returns Err(InvalidStockQuantity(0))

        assertEquals(InventoryRefused(InvalidStockQuantity(0)), service.receiveStock(id, 0).getError())
        coVerifyCalled { serviceLog.recordError(InventoryRefused(InvalidStockQuantity(0))) }
    }

    @Test
    fun `removing more than is available names the product`() = runBlocking {
        coEvery { inventory.remove(id, 8, at) } returns
            Err(RepositoryInsufficientStock(listOf(StockShortage(id, requested = 8, available = 7))))

        assertEquals(
            InsufficientStock(listOf(ProductShortage(id, lamp.translations, requested = 8, available = 7))),
            service.removeStock(id, 8).getError()
        )
    }

    /** The product's events from its creation, each version costing a dollar more than the one before, from $10.00 */
    private fun historyOf(versions: Int): List<Product> {
        val created = Product.create(
            id,
            sku = "LAMP-1",
            texts = texts("Lamp"),
            attributes = emptyMap(),
            price = cents(1000),
            createdAt = at
        ).unwrap()
        val events = mutableListOf<ProductEvent>(created)
        var product = Product.applyCreate(created)
        for (version in 1 until versions) {
            val repriced = checkNotNull(product.update(product.translations.toInput(), emptyMap(), cents(1000L + version * 100), at).unwrap())
            events += repriced
            product = product.applyEvent(repriced)
        }
        val products = Product.versions(events)
        coEvery { productRepository.findById(id) } returns products.last()
        coEvery { productRepository.findEvents(id, any(), any()) } answers {
            events.filter { it.sequenceNumber in secondArg<Int>()..thirdArg<Int>() }
        }
        products.forEach { product -> coEvery { productRepository.findVersion(id, product.version) } returns product }
        return products
    }

    @Test
    fun `find product history gives each version with what changed`() = runBlocking {
        val _ = historyOf(versions = 2)

        val history = service.findProductHistory(id).unwrap()

        assertEquals(listOf(1, 0), history.items.map { it.product.version })
        assertEquals(listOf(PriceChanged(Money.usd(1000).unwrap(), Money.usd(1100).unwrap())), history.items[0].changes)
        assertEquals(emptyList(), history.items[1].changes)
        assertEquals(null, history.next)
    }

    @Test
    fun `find product history gives a page at a time latest first with the change at each pages edge`() = runBlocking {
        val _ = historyOf(versions = 5)

        val first = service.findProductHistory(id, size = 2).unwrap()
        val second = service.findProductHistory(id, first.next, size = 2).unwrap()
        val last = service.findProductHistory(id, second.next, size = 2).unwrap()

        assertEquals(
            listOf(listOf(4, 3), listOf(2, 1), listOf(0)),
            listOf(first, second, last).map { page -> page.items.map { it.product.version } }
        )
        assertEquals(null, last.next)
        // Version 1 is the oldest on its page, and its change is still from version 0, on the next
        assertEquals(listOf(PriceChanged(Money.usd(1000).unwrap(), Money.usd(1100).unwrap())), second.items[1].changes)
        assertEquals(emptyList(), last.items.single().changes)
    }

    @Test
    fun `find product history reports an unknown product`() = runBlocking {
        val unknown = ProductId.random()

        assertEquals(ProductRefused(ProductNotFound(unknown)), service.findProductHistory(unknown).getError())
    }

    @Test
    fun `find sales gives each product that sold in the reports order`() = runBlocking {
        val desk = newProduct(ProductId.random(), "Desk")
        coEvery { productSales.findPage(null, Page.SIZE) } returns Page(
            listOf(SoldProduct(desk.id, 3, Money.usd(3000).unwrap()), SoldProduct(id, 1, Money.usd(1000).unwrap())),
            next = null
        )
        coEvery { productRepository.findByIds(setOf(desk.id, id)) } returns mapOf(desk.id to desk, id to lamp)

        val sales = service.findSales()

        assertEquals(listOf(desk, lamp), sales.items.map { it.product })
        assertEquals(listOf(3, 1), sales.items.map { it.unitsSold })
    }

    @Test
    fun `rebuild sales reports that it rebuilt`() = runBlocking {
        val summary = SalesSummary(orders = 2, revenue = Money.usd(4000).unwrap())
        coEvery { productSales.rebuild() } returns summary

        assertEquals(summary, service.rebuildSales())
        coVerifyCalled { serviceLog.recordEvent(SalesRebuilt(at, 2)) }
    }

    @Test
    fun `rebuild search reports how many products it wrote`() = runBlocking {
        coEvery { productSearch.rebuild() } returns 2

        assertEquals(2, service.rebuildSearch())
        coVerifyCalled { serviceLog.recordEvent(SearchRebuilt(at, 2)) }
    }

    @Test
    fun `create attribute saves it`() = runBlocking {
        val created = service.createAttribute(mapOf("en" to "Color", "es" to "Color")).unwrap()

        assertEquals(listOf<AttributeEvent>(Attribute.create(created.id, mapOf("en" to "Color", "es" to "Color"), at).unwrap()), attributeSaves)
    }

    @Test
    fun `rename attribute refuses a stale version and reports it`() = runBlocking {
        val renamed = color.applyEvent(checkNotNull(color.rename(mapOf("en" to "Shade"), at).unwrap()))
        coEvery { attributeRepository.findById(color.id) } returns renamed

        val refused = AttributeRefused(AttributeVersionConflict(color.id, currentVersion = 1, sequenceNumber = 1))
        assertEquals(refused, service.renameAttribute(color.id, version = 0, names = mapOf("en" to "Hue")).getError())
        coVerifyCalled { serviceLog.recordError(refused) }
        coVerifyCalled(times = 0) { attributeRepository.save(any()) }
    }

    @Test
    fun `a product its family does not list yet is updated without changing the family`() = runBlocking {
        val (product, saves) = lampInFamily()
        coEvery { productFamilyRepository.findById(family.id) } returns newFamily

        val _ = updateAttributes(product, listOf("Navy")).unwrap()

        assertEquals(
            listOf<Any>(checkNotNull(product.update(product.translations.toInput(), mapOf(color.id to listOf("Navy")), cents(1500), at).unwrap())),
            saves
        )
    }

    @Test
    fun `update product reports every problem with its values`() = runBlocking {
        val problems = lamp.update(texts("Lamp"), mapOf(color.id to listOf("")), cents(-1), at).getError()

        assertEquals(
            InvalidProduct(checkNotNull(problems)),
            service.updateProduct(id, version = 0, texts = texts("Lamp"), attributes = mapOf(color.id to listOf("")), price = cents(-1)).getError()
        )
        coVerifyCalled(times = 0) { productRepository.save(any()) }
    }

    @Test
    fun `a photo change saved first by another request is refused`() = runBlocking {
        val photo = PhotoId.random()
        coEvery { photoStore.contains(photo) } returns true
        val conflict = ProductVersionConflict(id, 1, 1)
        coEvery { productRepository.save(lamp.addPhoto(photo, at).unwrap()) } returns Err(conflict)

        assertEquals(ProductRefused(conflict), service.addPhoto(id, version = 0, photo).getError())
    }

    @Test
    fun `find product history before the first version is empty`() = runBlocking {
        val _ = historyOf(versions = 2)

        val page = service.findProductHistory(id, ProductHistoryCursor(0)).unwrap()

        assertEquals(emptyList(), page.items)
        assertEquals(null, page.next)
    }

    @Test
    fun `find product history throws when a version before the page is missing`() = runBlocking {
        val _ = historyOf(versions = 3)
        coEvery { productRepository.findVersion(id, 0) } returns null

        val error = assertFailsWith<IllegalStateException> { service.findProductHistory(id, size = 2) }

        assertEquals("Product $id has no version 0, though it has later ones", error.message)
    }

    @Test
    fun `find sales throws when a product that sold is missing`() = runBlocking {
        val missing = ProductId.random()
        coEvery { productSales.findPage(null, Page.SIZE) } returns Page(listOf(SoldProduct(missing, 1, Money.usd(1000).unwrap())), next = null)
        coEvery { productRepository.findByIds(setOf(missing)) } returns emptyMap()

        val error = assertFailsWith<IllegalStateException> { service.findSales() }

        assertEquals("Product $missing has sold, although products are never deleted", error.message)
    }

    @Test
    fun `find orders and attributes give the repositories pages from the start`() = runBlocking {
        val orders = Page<Order, OrderCursor>(emptyList(), next = null)
        val attributes = Page<Attribute, AttributeCursor>(listOf(color), next = null)
        coEvery { orderRepository.findPage(null, Page.SIZE) } returns orders
        coEvery { attributeRepository.findPage(null, Page.SIZE) } returns attributes

        assertEquals(orders, service.findOrders())
        assertEquals(attributes, service.findAttributes())
    }

    @Test
    fun `create attribute reports names it can't take and saves nothing`() = runBlocking {
        val problems = checkNotNull(Attribute.create(AttributeId.random(), mapOf("es" to "Color"), at).getError())

        assertEquals(InvalidAttribute(problems), service.createAttribute(mapOf("es" to "Color")).getError())
        coVerifyCalled(times = 0) { attributeRepository.save(any()) }
    }

    @Test
    fun `create attribute reports one that could not be saved`() = runBlocking {
        coEvery { attributeRepository.save(any()) } answers { Err(AttributeAlreadyExists(firstArg<AttributeEvent>().attributeId)) }

        assertIs<AttributeRefused>(service.createAttribute(mapOf("en" to "Color")).getError())
    }

    @Test
    fun `rename attribute saves the new names`() = runBlocking {
        coEvery { attributeRepository.findById(color.id) } returns color
        val renamed = checkNotNull(color.rename(mapOf("en" to "Shade"), at).unwrap())

        assertEquals(color.applyEvent(renamed), service.renameAttribute(color.id, version = 0, names = mapOf("en" to "Shade")).unwrap())
        assertEquals(listOf<AttributeEvent>(renamed), attributeSaves)
    }

    @Test
    fun `rename attribute to the same names saves nothing`() = runBlocking {
        coEvery { attributeRepository.findById(color.id) } returns color

        assertEquals(color, service.renameAttribute(color.id, version = 0, names = mapOf("en" to "Color")).unwrap())
        coVerifyCalled(times = 0) { attributeRepository.save(any()) }
    }

    @Test
    fun `rename attribute reports an unknown attribute or names it can't take`() = runBlocking {
        val unknown = AttributeId.random()
        coEvery { attributeRepository.findById(unknown) } returns null
        coEvery { attributeRepository.findById(color.id) } returns color
        val problems = checkNotNull(color.rename(mapOf("es" to "Color"), at).getError())

        assertEquals(AttributeRefused(AttributeNotFound(unknown)), service.renameAttribute(unknown, version = 0, names = mapOf("en" to "Hue")).getError())
        assertEquals(InvalidAttribute(problems), service.renameAttribute(color.id, version = 0, names = mapOf("es" to "Color")).getError())
    }

    @Test
    fun `rename attribute reports a rename saved first by another request`() = runBlocking {
        coEvery { attributeRepository.findById(color.id) } returns color
        val conflict = AttributeVersionConflict(color.id, currentVersion = 1, sequenceNumber = 1)
        coEvery { attributeRepository.save(any()) } returns Err(conflict)

        assertEquals(AttributeRefused(conflict), service.renameAttribute(color.id, version = 0, names = mapOf("en" to "Hue")).getError())
    }
}
