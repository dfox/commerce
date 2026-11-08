package io.dfox.commerce.service.admin

import com.github.michaelbull.result.*
import io.dfox.commerce.service.admin.AdminServiceError.DuplicateSku
import io.dfox.commerce.service.admin.AdminServiceError.InsufficientStock
import io.dfox.commerce.service.admin.AdminServiceError.InvalidProduct
import io.dfox.commerce.service.admin.AdminServiceError.InvalidQuantity
import io.dfox.commerce.service.admin.AdminServiceError.ProductChanged
import io.dfox.commerce.service.admin.AdminServiceError.ProductNotFound
import io.dfox.commerce.service.admin.AdminServiceError.StockLimitExceeded
import io.dfox.commerce.domain.cart.*
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.domain.order.*
import io.dfox.commerce.domain.product.*
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.math.BigDecimal
import kotlin.time.Instant
import io.dfox.commerce.domain.product.DuplicateSku as RepositoryDuplicateSku
import io.dfox.commerce.domain.inventory.InsufficientStock as RepositoryInsufficientStock
import io.dfox.commerce.domain.product.ProductNotFound as RepositoryProductNotFound
import io.dfox.commerce.domain.inventory.StockLimitExceeded as RepositoryStockLimitExceeded
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.eventFlow
import io.dfox.commerce.service.now

data class ProductWithStock(val product: Product, val stock: StockLevel)

class AdminService(
    private val productRepository: ProductRepository,
    private val inventoryRepository: InventoryRepository,
    private val orderRepository: OrderRepository,
    private val clock: () -> Instant = ::now
) {
    val events: SharedFlow<ProductEvent> = productRepository.events

    private val _errors = eventFlow<AdminServiceError>()

    val errors: SharedFlow<AdminServiceError> = _errors.asSharedFlow()

    suspend fun findProducts(): List<ProductWithStock> {
        val products = productRepository.findAll()
        val stock = inventoryRepository.findStock(products.map { it.id }.toSet(), clock())
        return products.map { product -> ProductWithStock(product, stock.getValue(product.id)) }
    }

    /** Every order, newest first */
    suspend fun findOrders(): List<Order> = orderRepository.findAll()

    suspend fun createProduct(
        sku: String,
        texts: Map<String, ProductTextInput>,
        price: BigDecimal
    ): Result<ProductWithStock, AdminServiceError> =
        Product.create(ProductId.random(), sku, texts, price, clock())
            .mapError { errors -> InvalidProduct(errors) }
            .andThen { event ->
                productRepository.save(event)
                    .map { withStock(Product.applyCreate(event)) }
                    .mapError { error -> error.toServiceError() }
            }
            .publishError()

    /** [version] is the one that the caller read, so that a stale change can't undo a newer one. */
    suspend fun updateProduct(
        id: ProductId,
        version: Int,
        texts: Map<String, ProductTextInput>,
        price: BigDecimal
    ): Result<ProductWithStock, AdminServiceError> =
        tryToUpdateProduct(id, version, texts, price).publishError()

    private suspend fun tryToUpdateProduct(
        id: ProductId,
        version: Int,
        texts: Map<String, ProductTextInput>,
        price: BigDecimal
    ): Result<ProductWithStock, AdminServiceError> {
        val product = productRepository.findById(id)
            ?: return Err(ProductNotFound(id))
        // Checked first, so that fixing a stale form's mistakes doesn't then find it out of date
        if (version != product.version) {
            return Err(ProductChanged(id))
        }

        return product.update(texts, price, clock())
            .mapError { errors -> InvalidProduct(errors) }
            .andThen { event ->
                productRepository.save(event)
                    .map { withStock(product.applyEvent(event)) }
                    .mapError { error -> error.toServiceError() }
            }
    }

    suspend fun receiveStock(id: ProductId, quantity: Int): Result<ProductWithStock, AdminServiceError> =
        changeStock(id) { inventoryRepository.receive(id, quantity, clock()) }

    suspend fun removeStock(id: ProductId, quantity: Int): Result<ProductWithStock, AdminServiceError> =
        changeStock(id) { inventoryRepository.remove(id, quantity, clock()) }

    private suspend fun changeStock(
        id: ProductId,
        change: suspend () -> Result<Unit, InventoryError>
    ): Result<ProductWithStock, AdminServiceError> =
        tryToChangeStock(id, change).publishError()

    private fun <T> Result<T, AdminServiceError>.publishError(): Result<T, AdminServiceError> =
        onErr { error -> _errors.tryEmit(error) }

    private suspend fun tryToChangeStock(
        id: ProductId,
        change: suspend () -> Result<Unit, InventoryError>
    ): Result<ProductWithStock, AdminServiceError> {
        // Inventory accepts any ID, because it knows nothing about products
        val product = productRepository.findById(id)
            ?: return Err(ProductNotFound(id))

        return change()
            .map { withStock(product) }
            .mapError { error -> error.toServiceError(product) }
    }

    private suspend fun withStock(product: Product): ProductWithStock {
        val stock = inventoryRepository.findStock(setOf(product.id), clock())
        return ProductWithStock(product, stock.getValue(product.id))
    }

    private fun ProductError.toServiceError(): AdminServiceError =
        when (this) {
            is RepositoryDuplicateSku -> DuplicateSku(sku)
            is RepositoryProductNotFound -> ProductNotFound(productId)
            is ProductVersionConflict -> ProductChanged(productId)
            is ProductAlreadyExists ->
                throw IllegalStateException("Product already exists: $productId")
        }

    private fun InventoryError.toServiceError(product: Product): AdminServiceError =
        when (this) {
            is InvalidStockQuantity -> InvalidQuantity(quantity)
            is RepositoryStockLimitExceeded -> StockLimitExceeded(onHand, received)
            is RepositoryInsufficientStock -> InsufficientStock(
                shortages.map { shortage ->
                    ProductShortage(
                        shortage.productId,
                        product.translations,
                        shortage.requested,
                        shortage.available
                    )
                }
            )
            is ActiveReservationExists,
            is ReservationClosed,
            is ReservationInProgress,
            is ReservationNotFound ->
                throw IllegalStateException("Unexpected error for product ${product.id}: $this")
        }
}
