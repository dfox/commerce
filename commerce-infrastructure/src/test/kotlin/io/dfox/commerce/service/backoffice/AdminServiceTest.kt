package io.dfox.commerce.service.backoffice

import io.dfox.commerce.infrastructure.inventoryRepository
import io.dfox.commerce.infrastructure.orderRepository
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.deadLetterRepository
import io.dfox.commerce.infrastructure.productRepository
import io.dfox.commerce.infrastructure.attributeRepository
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.domain.catalog.attribute.AttributeVersionConflict
import io.dfox.commerce.service.backoffice.AdminServiceError.AttributeRefused
import io.dfox.commerce.service.backoffice.AdminServiceError.AttributesNotFound
import io.dfox.commerce.domain.Page
import io.dfox.commerce.service.catalog.search.ProductCursor
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductSearch
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.infrastructure.catalog.search.CaughtUpProductSearch
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.infrastructure.messaging.Messaging
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.domain.inventory.StockLimitExceeded
import io.dfox.commerce.domain.inventory.InvalidStockQuantity
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.domain.catalog.product.ProductNotFound
import io.dfox.commerce.domain.catalog.product.PhotoNotOnProduct
import io.dfox.commerce.domain.catalog.photo.Photo
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.photo.pngBytes
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.product.toInput
import java.math.BigDecimal
import io.dfox.commerce.validation.PatternMismatch
import io.dfox.commerce.validation.Negative
import io.dfox.commerce.validation.FieldInvalid
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.service.backoffice.AdminServiceError.*
import io.dfox.commerce.infrastructure.inventory.testInventory
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.order.OrderPlaced
import io.dfox.commerce.domain.catalog.product.ProductChange.PriceChanged
import io.dfox.commerce.domain.catalog.product.changePrice
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.ProductRepositoryError
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.StockLevel
import io.dfox.commerce.domain.catalog.product.saveNew
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import io.dfox.commerce.service.ProductShortage

class AdminServiceTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val id = ProductId.random()
    private val startedAt = Instant.parse("2026-01-01T12:00:00Z")
    private var time = startedAt

    /** Runs an action just before the next save, as if another writer got in after the caller's read */
    private class InterleavingProductRepository(
        private val delegate: ProductRepository
    ) : ProductRepository by delegate {

        var beforeNextSave: (suspend () -> Unit)? = null

        override suspend fun save(event: ProductEvent): Result<Unit, ProductRepositoryError> {
            val action = beforeNextSave
            beforeNextSave = null
            action?.invoke()
            return delegate.save(event)
        }
    }

    private val productsLog = servers.log(TopicSpecs.products)
    /**
     * Finds [stale] first as well, as a search can when it outlived the topics it was built from,
     * since products are never deleted
     */
    private class StaleProductSearch(
        private val delegate: ProductSearch,
        private val stale: ProductId
    ) : ProductSearch by delegate {

        override suspend fun search(
            query: ProductQuery,
            filter: ProductFilter,
            language: SortLanguage,
            after: ProductCursor?,
            size: Int
        ): Page<ProductId, ProductCursor> {
            val found = delegate.search(
                query,
                filter,
                language,
                after,
                size
            )
            return Page(listOf(stale) + found.items, found.next)
        }
    }

    private val productRepository = InterleavingProductRepository(servers.productRepository())
    private val productSearch = CaughtUpProductSearch(productsLog, productRepository, servers.searchIndex(IndexedProductSearch.SORTS))
    private val items = servers.inventoryRepository()
    private val inventory = servers.testInventory()
    private val salesLog = servers.log(TopicSpecs.sales)
    private val ordersLog = servers.log(TopicSpecs.orders)
    private val orderRepository = servers.orderRepository()
    private val serviceLog = RecordingServiceLog()
    private val attributeRepository = servers.attributeRepository()
    private val service = AdminService(
        productRepository,
        attributeRepository,
        productSearch,
        inventory,
        orderRepository,
        productSales = servers.salesReport,
        subscriptions = Messaging(subscriptions = emptyList(), deadLetters = servers.deadLetterRepository()),
        photoStore = servers.photoStore,
        serviceLog
    ) { time }

    /** An order for [quantity] of each product at $10.00 each */
    private fun placed(quantity: Int, productIds: List<ProductId>): OrderPlaced =
        Order.place(
            id = OrderId.random(),
            cartId = CartId.random(),
            lines = productIds.map { productId ->
                OrderLine(
                    productId,
                    sku = sku("SKU"),
                    translations = ProductTranslations.default("Lamp", "A description").unwrap(),
                    quantity,
                    unitPrice = Money.usd(1000).unwrap(),
                    photo = null
                )
            },
            captureId = "cap_test",
            placedAt = time
        )

    private suspend fun saveProduct(stock: Int = 10) {
        productRepository.saveNew(id, name = "Lamp")
        inventory.receive(id, stock, time).unwrap()
    }

    private suspend fun reserve(quantity: Int) {
        val reservation = ReservationRequest(
            id = ReservationId.random(),
            holder = "cart-1",
            lines = listOf(ReservationLine(id, quantity)),
            expiresAt = startedAt + 10.minutes
        )
        val _ = inventory.reserve(reservation, time).unwrap()
    }

    private suspend fun stock() =
        service.findProducts(SortLanguage.ENGLISH).items.single { it.product.id == id }.stock

    @Test
    fun testFindProductFindsOneWithItsStockAndReportsAnUnknownOne() = runBlocking {
        saveProduct()
        reserve(3)
        val unknown = ProductId.random()

        assertEquals(StockLevel(10, 3), service.findProduct(id).unwrap().stock)
        assertEquals(ProductRefused(ProductNotFound(unknown)), service.findProduct(unknown).getError())
        assertEquals(listOf(ProductRefused(ProductNotFound(unknown))), serviceLog.errors)
    }

    @Test
    fun testFindProductsIncludesStockAndZeroForNoStock() = runBlocking {
        saveProduct()
        reserve(3)
        val unstocked = ProductId.random()
        productRepository.saveNew(unstocked, name = "Unstocked", sku = "unstocked")

        val products = service.findProducts(SortLanguage.ENGLISH).items

        assertEquals(listOf("Lamp", "Unstocked"), products.map { it.product.name })
        assertEquals(StockLevel(10, 3), products[0].stock)
        assertEquals(7, products[0].stock.available)
        assertEquals(StockLevel(0, 0), products[1].stock)
    }

    @Test
    fun testFindProductsCountsAnExpiredReservationsStockAsAvailable() = runBlocking {
        saveProduct()
        reserve(3)

        time = startedAt + 11.minutes

        assertEquals(StockLevel(10, 0), stock())
        assertEquals(3, items.findItem(id)?.reserved)
    }

    @Test
    fun testCreateProductSavesIt() = runBlocking {
        val created = service.createProduct(sku = "SKU-1", texts = ProductTranslations.default("Lamp", "A lamp").unwrap().toInput(), attributes = emptyMap(), price = cents(1999)).unwrap()

        assertEquals(0, created.product.version)
        assertEquals(Money.usd(1999).unwrap(), created.product.price)
        assertEquals(StockLevel(0, 0), created.stock)
        assertEquals(created.product, productRepository.findById(created.product.id))
    }

    @Test
    fun testCreateProductReportsEveryProblem() = runBlocking {
        assertEquals(
            InvalidProduct(listOf(FieldInvalid("sku", PatternMismatch("\\S+", "")), FieldInvalid("price", Negative(BigDecimal("-0.01"))))),
            service.createProduct(sku = "", texts = ProductTranslations.default("Lamp", "A description").unwrap().toInput(), attributes = emptyMap(), price = cents(-1)).getError()
        )
    }

    @Test
    fun testCreateProductReportsDuplicateSku() = runBlocking {
        val _ = service.createProduct(sku = "SKU-1", texts = ProductTranslations.default("Lamp", "A description").unwrap().toInput(), attributes = emptyMap(), price = cents(1)).unwrap()

        assertEquals(ProductRefused(DuplicateSku(sku("SKU-1"))), service.createProduct(sku = "SKU-1", texts = ProductTranslations.default("Other", "A description").unwrap().toInput(), attributes = emptyMap(), price = cents(1)).getError())
    }

    /** Stores a photo, as an upload does, and gives its ID */
    private suspend fun uploaded(): PhotoId =
        PhotoId.random().also { photoId -> servers.photoStore.save(photoId, Photo.of(pngBytes()).unwrap()) }

    @Test
    fun testAddingAnUploadedPhotoSavesItAfterTheOthers() = runBlocking {
        saveProduct()
        val first = uploaded()
        val second = uploaded()

        val _ = service.addPhoto(id, version = 0, first).unwrap()
        val added = service.addPhoto(id, version = 1, second).unwrap()

        assertEquals(listOf(first, second), added.product.photos)
        assertEquals(StockLevel(10, 0), added.stock)
        assertEquals(added.product, productRepository.findById(id))
    }

    @Test
    fun testAPhotoThatWasNeverUploadedCannotBeAdded() = runBlocking {
        saveProduct()
        val missing = PhotoId.random()

        assertEquals(PhotosNotFound(setOf(missing)), service.addPhoto(id, version = 0, missing).getError())
        assertEquals(listOf<ServiceError>(PhotosNotFound(setOf(missing))), serviceLog.errors)
    }

    @Test
    fun testAPhotoChangeFromAStaleVersionIsRefused() = runBlocking {
        saveProduct()
        val photo = uploaded()
        val _ = service.addPhoto(id, version = 0, photo).unwrap()

        assertEquals(ProductRefused(ProductVersionConflict(id, 1, 1)), service.removePhoto(id, version = 0, photo).getError())
    }

    @Test
    fun testRemovingAndReorderingPhotosSavesTheChange() = runBlocking {
        saveProduct()
        val first = uploaded()
        val second = uploaded()
        val third = uploaded()
        listOf(first, second, third).forEachIndexed { version, photo -> val _ = service.addPhoto(id, version, photo).unwrap() }

        val _ = service.removePhoto(id, version = 3, second).unwrap()
        val reordered = service.reorderPhotos(id, version = 4, listOf(third, first)).unwrap()

        assertEquals(listOf(third, first), reordered.product.photos)
        assertEquals(reordered.product, productRepository.findById(id))
    }

    @Test
    fun testReorderingIntoTheSameOrderSavesNothing() = runBlocking {
        saveProduct()
        val photo = uploaded()
        val added = service.addPhoto(id, version = 0, photo).unwrap()

        assertEquals(added.product, service.reorderPhotos(id, version = 1, listOf(photo)).unwrap().product)
        assertEquals(1, productRepository.findById(id)?.version)
    }

    @Test
    fun testAPhotoChangeTheProductRefusesIsPassedOn() = runBlocking {
        saveProduct()
        val missing = PhotoId.random()

        assertEquals(ProductRefused(PhotoNotOnProduct(id, missing)), service.removePhoto(id, version = 0, missing).getError())
    }

    @Test
    fun testUpdateProductSavesTheChange() = runBlocking {
        saveProduct()
        reserve(1)

        val updated = service.updateProduct(
            id,
            version = 0,
            texts = ProductTranslations.default("Desk Lamp", "New").unwrap().toInput(),
            attributes = emptyMap(),
            price = cents(2500)
        ).unwrap()

        assertEquals(1, updated.product.version)
        assertEquals("Desk Lamp", updated.product.name)
        assertEquals(StockLevel(10, 1), updated.stock)
        assertEquals(updated.product, productRepository.findById(id))
    }

    @Test
    fun testUpdateProductThatChangesNothingSavesNothing() = runBlocking {
        saveProduct()
        val product = assertNotNull(productRepository.findById(id))

        val updated = service.updateProduct(id, version = 0, texts = product.translations.toInput(), attributes = emptyMap(), price = cents(1000)).unwrap()

        assertEquals(product, updated.product)
        assertEquals(product, productRepository.findById(id))
    }

    @Test
    fun testUpdateProductReportsUnknownProduct() = runBlocking {
        assertEquals(
            ProductRefused(ProductNotFound(id)),
            service.updateProduct(
                id,
                version = 0,
                texts = ProductTranslations.default("Lamp", "A description").unwrap().toInput(),
                attributes = emptyMap(),
                price = cents(1)
            ).getError()
        )
    }

    @Test
    fun testUpdateProductRejectsAStaleVersion() = runBlocking {
        saveProduct()
        val _ = service.updateProduct(
            id,
            version = 0,
            texts = ProductTranslations.default("Newer", "A description").unwrap().toInput(),
            attributes = emptyMap(),
            price = cents(1)
        ).unwrap()

        assertEquals(
            ProductRefused(ProductVersionConflict(id, 1, 1)),
            service.updateProduct(
                id,
                version = 0,
                texts = ProductTranslations.default("Stale", "A description").unwrap().toInput(),
                attributes = emptyMap(),
                price = cents(2)
            ).getError()
        )
        assertEquals("Newer", productRepository.findById(id)?.name)
    }

    @Test
    fun testUpdateProductReportsAChangeAfterItsCheck() = runBlocking {
        saveProduct()
        productRepository.beforeNextSave = {
            val _ = service.updateProduct(
                id,
                version = 0,
                texts = ProductTranslations.default("Newer", "A description").unwrap().toInput(),
                attributes = emptyMap(),
                price = cents(1)
            ).unwrap()
        }

        assertEquals(
            ProductRefused(ProductVersionConflict(id, 1, 1)),
            service.updateProduct(
                id,
                version = 0,
                texts = ProductTranslations.default("Stale", "A description").unwrap().toInput(),
                attributes = emptyMap(),
                price = cents(2)
            ).getError()
        )
        assertEquals("Newer", productRepository.findById(id)?.name)
    }

    @Test
    fun testUpdateProductReportsAStaleVersionBeforeInvalidValues() = runBlocking {
        saveProduct()
        val _ = service.updateProduct(
            id,
            version = 0,
            texts = ProductTranslations.default("Newer", "A description").unwrap().toInput(),
            attributes = emptyMap(),
            price = cents(1)
        ).unwrap()

        assertEquals(
            ProductRefused(ProductVersionConflict(id, 1, 1)),
            service.updateProduct(
                id,
                version = 0,
                texts = ProductTranslations.default("Newest", "A description").unwrap().toInput(),
                attributes = emptyMap(),
                price = cents(-1)
            ).getError()
        )
    }

    @Test
    fun testReceiveStockAddsToOnHand() = runBlocking {
        saveProduct()

        assertEquals(StockLevel(15, 0), service.receiveStock(id, 5).unwrap().stock)
    }

    @Test
    fun testReceiveStockCanStockAProductForTheFirstTime() = runBlocking {
        productRepository.saveNew(id)

        assertEquals(StockLevel(5, 0), service.receiveStock(id, 5).unwrap().stock)
    }

    @Test
    fun testStockChangesReportUnknownProductAndChangeNothing() = runBlocking {
        assertEquals(ProductRefused(ProductNotFound(id)), service.receiveStock(id, 5).getError())
        assertEquals(ProductRefused(ProductNotFound(id)), service.removeStock(id, 5).getError())
        assertEquals(null, items.findItem(id))
    }

    @Test
    fun testStockChangesReportInvalidQuantity() = runBlocking {
        saveProduct()

        assertEquals(InventoryRefused(InvalidStockQuantity(0)), service.receiveStock(id, 0).getError())
        assertEquals(InventoryRefused(InvalidStockQuantity(-1)), service.removeStock(id, -1).getError())
    }

    @Test
    fun testReceiveStockReportsGoingOverTheLimit() = runBlocking {
        saveProduct(stock = Int.MAX_VALUE)

        assertEquals(InventoryRefused(StockLimitExceeded(id, Int.MAX_VALUE, 1)), service.receiveStock(id, 1).getError())
    }

    @Test
    fun testRemoveStockTakesFromOnHand() = runBlocking {
        saveProduct()

        assertEquals(StockLevel(7, 0), service.removeStock(id, 3).unwrap().stock)
    }

    @Test
    fun testRemoveStockCannotTakeReservedStock() = runBlocking {
        saveProduct()
        reserve(4)

        assertEquals(
            InsufficientStock(listOf(
                ProductShortage(
                    productId = id,
                    translations = ProductTranslations.default("Lamp", "A product").unwrap(),
                    requested = 7,
                    available = 6
                )
            )),
            service.removeStock(id, 7).getError()
        )
        assertEquals(StockLevel(10, 4), stock())
        assertEquals(StockLevel(4, 4), service.removeStock(id, 6).unwrap().stock)
    }

    @Test
    fun testFindProductHistoryGivesEachVersionWithWhatChanged() = runBlocking {
        saveProduct()
        productRepository.changePrice(id, 1200)

        val history = service.findProductHistory(id).unwrap()

        assertEquals(listOf(1, 0), history.items.map { it.product.version })
        assertEquals(listOf(PriceChanged(Money.usd(1000).unwrap(), Money.usd(1200).unwrap())), history.items[0].changes)
        assertEquals(emptyList(), history.items[1].changes)
        assertEquals(null, history.next)
    }

    @Test
    fun testFindProductHistoryGivesAPageAtATimeLatestFirstWithTheChangeAtEachPagesEdge() = runBlocking {
        // Versions 0 to 4, each costing a dollar more than the one before
        saveProduct()
        (1..4).forEach { version -> productRepository.changePrice(id, 1000L + version * 100) }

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
    fun testFindProductHistoryReportsAnUnknownProduct() = runBlocking {
        assertEquals(ProductRefused(ProductNotFound(id)), service.findProductHistory(id).getError())
    }

    /** Saves [order], which publishes its sale to sales' log, where a rebuild reads it */
    private suspend fun recordSale(order: OrderPlaced) = orderRepository.save(order).unwrap()

    @Test
    fun testRebuildSalesCountsEveryOrderBestSellerFirst() = runBlocking {
        val other = ProductId.random()
        saveProduct()
        productRepository.saveNew(other, name = "Desk")
        recordSale(placed(1, listOf(id, other)))
        recordSale(placed(2, listOf(other)))

        assertEquals(2, service.rebuildSales().orders)

        val sales = service.findSales()
        assertEquals(listOf(other, id), sales.items.map { it.product.id })
        assertEquals(listOf(3, 1), sales.items.map { it.unitsSold })
        assertEquals(Money.usd(3000).unwrap(), sales.items[0].revenue)
        assertEquals(null, sales.next)
    }

    @Test
    fun testRevenueIsTheTotalOfTheSalesAfterARebuild() = runBlocking {
        val other = ProductId.random()
        saveProduct()
        productRepository.saveNew(other, name = "Desk")
        recordSale(placed(1, listOf(id, other)))
        recordSale(placed(2, listOf(other)))

        val _ = service.rebuildSales()

        assertEquals(Money.usd(4000).unwrap(), service.followRevenue().first())
    }

    @Test
    fun testFindProductsFindsWhatTheQueryMatchesInOrderOfTheirNames() = runBlocking {
        saveProduct()
        val desk = ProductId.random()
        productRepository.saveNew(desk, name = "Desk lamp", sku = "DESK-1")
        productRepository.saveNew(ProductId.random(), name = "Chair", sku = "CHAIR-1")

        val found = service.findProducts(SortLanguage.ENGLISH, ProductQuery.of("lamp").unwrap()).items

        assertEquals(listOf(desk, id), found.map { it.product.id })
        assertEquals(StockLevel(10, 0), found[1].stock)
    }

    @Test
    fun testFindProductsLeavesOutAProductTheSearchHasButTheCatalogDoesNot() = runBlocking {
        saveProduct()
        val stale = ProductId.random()
        val service = AdminService(
            productRepository,
            attributeRepository,
            StaleProductSearch(productSearch, stale),
            inventory,
            orderRepository,
            productSales = servers.salesReport,
            subscriptions = Messaging(subscriptions = emptyList(), deadLetters = servers.deadLetterRepository()),
            photoStore = servers.photoStore,
            serviceLog
        )

        assertEquals(listOf(id), service.findProducts(SortLanguage.ENGLISH).items.map { it.product.id })
    }

    @Test
    fun testRebuildSearchReportsHowManyProductsItWrote() = runBlocking {
        saveProduct()
        productRepository.saveNew(ProductId.random(), name = "Chair", sku = "CHAIR-1")

        assertEquals(2, service.rebuildSearch())

        assertEquals(listOf(SearchRebuilt(time, 2)), serviceLog.events)
    }

    @Test
    fun testRebuildSalesReportsThatItRebuilt() = runBlocking {
        saveProduct()
        recordSale(placed(1, listOf(id)))

        val _ = service.rebuildSales()

        assertEquals(listOf(SalesRebuilt(time, 1)), serviceLog.events)
    }

    @Test
    fun testCreateAttributeSavesIt() = runBlocking {
        val created = service.createAttribute(mapOf("en" to "Color", "es" to "Color")).unwrap()

        assertEquals(created, attributeRepository.findById(created.id))
    }

    @Test
    fun testRenameAttributeRefusesAStaleVersionAndReportsIt() = runBlocking {
        val created = service.createAttribute(mapOf("en" to "Shade")).unwrap()
        val _ = service.renameAttribute(created.id, version = 0, names = mapOf("en" to "Color")).unwrap()

        val refused = AttributeRefused(AttributeVersionConflict(created.id, currentVersion = 1, sequenceNumber = 1))
        assertEquals(refused, service.renameAttribute(created.id, version = 0, names = mapOf("en" to "Hue")).getError())
        assertEquals(listOf(refused), serviceLog.errors)
    }

    @Test
    fun testCreateProductNamesTheAttributesItHasValuesFor() = runBlocking {
        val color = service.createAttribute(mapOf("en" to "Color")).unwrap()

        val created = service.createProduct(
            sku = "SKU-1",
            texts = ProductTranslations.default("Lamp", "A lamp").unwrap().toInput(),
            attributes = mapOf(color.id to listOf("Blue")),
            price = cents(1999)
        ).unwrap()

        assertEquals(setOf(AttributeValue.of("Blue").unwrap()), created.product.attributes.byAttribute[color.id])
        assertEquals(mapOf(color.id to color), created.attributes)
    }

    @Test
    fun testCreateProductRefusesAnAttributeThatDoesNotExistAndSavesNothing() = runBlocking {
        val unknown = AttributeId.random()

        assertEquals(
            AttributesNotFound(setOf(unknown)),
            service.createProduct(
                sku = "SKU-1",
                texts = ProductTranslations.default("Lamp", "A lamp").unwrap().toInput(),
                attributes = mapOf(unknown to listOf("Blue")),
                price = cents(1999)
            ).getError()
        )
        assertNull(productRepository.findBySku(sku("SKU-1")))
    }

    @Test
    fun testUpdateProductRefusesAnAttributeThatDoesNotExist() = runBlocking {
        saveProduct()
        val product = assertNotNull(productRepository.findById(id))
        val unknown = AttributeId.random()

        assertEquals(
            AttributesNotFound(setOf(unknown)),
            service.updateProduct(
                id,
                version = 0,
                texts = product.translations.toInput(),
                attributes = mapOf(unknown to listOf("Blue")),
                price = cents(1000)
            ).getError()
        )
        assertEquals(0, productRepository.findById(id)?.version)
    }
}
