package io.dfox.commerce.service.admin

import io.dfox.commerce.domain.inventory.StockLimitExceeded
import io.dfox.commerce.domain.inventory.InvalidStockQuantity
import io.dfox.commerce.domain.product.ProductVersionConflict
import io.dfox.commerce.domain.product.ProductNotFound
import io.dfox.commerce.domain.product.DuplicateSku
import io.dfox.commerce.domain.product.sku
import io.dfox.commerce.domain.cart.CartId
import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.inventory.ReservationId
import io.dfox.commerce.domain.product.toInput
import java.math.BigDecimal
import io.dfox.commerce.validation.PatternMismatch
import io.dfox.commerce.validation.Negative
import io.dfox.commerce.validation.FieldInvalid
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.product.cents
import io.dfox.commerce.domain.product.ProductTranslations
import io.dfox.commerce.service.admin.AdminServiceError.*
import io.dfox.commerce.infrastructure.inventory.InMemoryInventoryRepository
import io.dfox.commerce.infrastructure.order.InMemoryOrderRepository
import io.dfox.commerce.infrastructure.product.InMemoryProductRepository
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.product.ProductEvent
import io.dfox.commerce.domain.product.ProductRepository
import io.dfox.commerce.domain.product.ProductRepositoryError
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.StockLevel
import io.dfox.commerce.domain.product.saveNew
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import io.dfox.commerce.service.ProductShortage

class AdminServiceTest {

    private val id = ProductId.random()
    private val startedAt = Instant.parse("2026-01-01T12:00:00Z")
    private var time = startedAt

    /** Runs an action just before the next save, as if another writer got in after the caller's read */
    private class InterleavingProductRepository(
        private val delegate: ProductRepository = InMemoryProductRepository()
    ) : ProductRepository by delegate {

        var beforeNextSave: (suspend () -> Unit)? = null

        override suspend fun save(event: ProductEvent): Result<Unit, ProductRepositoryError> {
            val action = beforeNextSave
            beforeNextSave = null
            action?.invoke()
            return delegate.save(event)
        }
    }

    private val productRepository = InterleavingProductRepository()
    private val inventoryRepository = InMemoryInventoryRepository()
    private val service = AdminService(productRepository, inventoryRepository, InMemoryOrderRepository()) { time }

    private suspend fun saveProduct(stock: Int = 10) {
        productRepository.saveNew(id, name = "Lamp")
        inventoryRepository.receive(id, stock, time).unwrap()
    }

    private suspend fun reserve(quantity: Int) {
        val reservation = Reservation(
            id = ReservationId.random(),
            cartId = CartId.random(),
            cartVersion = 1,
            lines = listOf(ReservationLine(id, quantity, Money.usd(1000).unwrap())),
            expiresAt = startedAt + 10.minutes
        )
        val _ = inventoryRepository.reserve(reservation, time).unwrap()
    }

    private suspend fun stock() =
        service.findProducts().single { it.product.id == id }.stock

    @Test
    fun testFindProductsIncludesStockAndZeroForNoStock() = runBlocking {
        saveProduct()
        reserve(3)
        val unstocked = ProductId.random()
        productRepository.saveNew(unstocked, name = "Unstocked")

        val products = service.findProducts()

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
        assertEquals(3, inventoryRepository.findItem(id)?.reserved)
    }

    @Test
    fun testCreateProductSavesIt() = runBlocking {
        val created = service.createProduct("SKU-1", ProductTranslations.default("Lamp", "A lamp").unwrap().toInput(), cents(1999)).unwrap()

        assertEquals(0, created.product.version)
        assertEquals(Money.usd(1999).unwrap(), created.product.price)
        assertEquals(StockLevel(0, 0), created.stock)
        assertEquals(created.product, productRepository.findById(created.product.id))
    }

    @Test
    fun testCreateProductReportsEveryProblem() = runBlocking {
        assertEquals(
            InvalidProduct(listOf(FieldInvalid("sku", PatternMismatch("\\S+", "")), FieldInvalid("price", Negative(BigDecimal("-0.01"))))),
            service.createProduct("", ProductTranslations.default("Lamp", "A description").unwrap().toInput(), cents(-1)).getError()
        )
    }

    @Test
    fun testCreateProductReportsDuplicateSku() = runBlocking {
        val _ = service.createProduct("SKU-1", ProductTranslations.default("Lamp", "A description").unwrap().toInput(), cents(1)).unwrap()

        assertEquals(ProductRefused(DuplicateSku(sku("SKU-1"))), service.createProduct("SKU-1", ProductTranslations.default("Other", "A description").unwrap().toInput(), cents(1)).getError())
    }

    @Test
    fun testUpdateProductSavesTheChange() = runBlocking {
        saveProduct()
        reserve(1)

        val updated = service.updateProduct(
            id,
            version = 0,
            texts = ProductTranslations.default("Desk Lamp", "New").unwrap().toInput(),
            price = cents(2500)
        ).unwrap()

        assertEquals(1, updated.product.version)
        assertEquals("Desk Lamp", updated.product.name)
        assertEquals(StockLevel(10, 1), updated.stock)
        assertEquals(updated.product, productRepository.findById(id))
    }

    @Test
    fun testUpdateProductReportsUnknownProduct() = runBlocking {
        assertEquals(
            ProductRefused(ProductNotFound(id)),
            service.updateProduct(
                id,
                version = 0,
                texts = ProductTranslations.default("Lamp", "A description").unwrap().toInput(),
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
            price = cents(1)
        ).unwrap()

        assertEquals(
            ProductRefused(ProductVersionConflict(id, 1, 1)),
            service.updateProduct(
                id,
                version = 0,
                texts = ProductTranslations.default("Stale", "A description").unwrap().toInput(),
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
                price = cents(1)
            ).unwrap()
        }

        assertEquals(
            ProductRefused(ProductVersionConflict(id, 1, 1)),
            service.updateProduct(
                id,
                version = 0,
                texts = ProductTranslations.default("Stale", "A description").unwrap().toInput(),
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
            price = cents(1)
        ).unwrap()

        assertEquals(
            ProductRefused(ProductVersionConflict(id, 1, 1)),
            service.updateProduct(
                id,
                version = 0,
                texts = ProductTranslations.default("Newest", "A description").unwrap().toInput(),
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
        assertEquals(null, inventoryRepository.findItem(id))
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
    fun testPublishesProductEventsFromTheRepository() = runBlocking {
        val created = service.createProduct("SKU-1", ProductTranslations.default("Lamp", "A description").unwrap().toInput(), cents(1)).unwrap()

        assertEquals(created.product.id, assertNotNull(service.events.replayCache.single()).productId)
    }
}
