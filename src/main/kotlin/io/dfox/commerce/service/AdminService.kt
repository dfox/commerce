package io.dfox.commerce.service

import com.github.michaelbull.result.*
import io.dfox.commerce.service.AdminServiceError.DuplicateSku
import io.dfox.commerce.service.AdminServiceError.InsufficientStock
import io.dfox.commerce.service.AdminServiceError.InvalidProduct
import io.dfox.commerce.service.AdminServiceError.InvalidQuantity
import io.dfox.commerce.service.AdminServiceError.ProductChanged
import io.dfox.commerce.service.AdminServiceError.ProductNotFound
import io.dfox.commerce.service.AdminServiceError.StockLimitExceeded
import io.dfox.commerce.domain.*
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.DuplicateSku as RepositoryDuplicateSku
import io.dfox.commerce.domain.InsufficientStock as RepositoryInsufficientStock
import io.dfox.commerce.domain.InvalidProduct as DomainInvalidProduct
import io.dfox.commerce.domain.ProductNotFound as RepositoryProductNotFound
import io.dfox.commerce.domain.StockLimitExceeded as RepositoryStockLimitExceeded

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
        translations: ProductTranslations,
        priceMinorUnits: Long
    ): Result<ProductWithStock, AdminServiceError> =
        Product.create(Uuid.random(), sku, translations, priceMinorUnits, clock())
            .mapError { error -> error.toServiceError() }
            .andThen { event ->
                productRepository.save(event)
                    .map { withStock(Product.applyCreate(event)) }
                    .mapError { error -> error.toServiceError() }
            }
            .publishError()

    /** [version] is the one that the caller read, so that a stale change can't undo a newer one. */
    suspend fun updateProduct(
        id: Uuid,
        version: Int,
        translations: ProductTranslations,
        priceMinorUnits: Long
    ): Result<ProductWithStock, AdminServiceError> =
        tryToUpdateProduct(id, version, translations, priceMinorUnits).publishError()

    private suspend fun tryToUpdateProduct(
        id: Uuid,
        version: Int,
        translations: ProductTranslations,
        priceMinorUnits: Long
    ): Result<ProductWithStock, AdminServiceError> {
        val product = productRepository.findById(id)
            ?: return Err(ProductNotFound(id))

        return product.update(translations, priceMinorUnits, clock())
            .mapError { error -> error.toServiceError() }
            .andThen { event ->
                if (version != product.version) {
                    Err(ProductChanged(id))
                }
                else {
                    productRepository.save(event)
                        .map { withStock(product.applyEvent(event)) }
                        .mapError { error -> error.toServiceError() }
                }
            }
    }

    suspend fun receiveStock(id: Uuid, quantity: Int): Result<ProductWithStock, AdminServiceError> =
        changeStock(id) { inventoryRepository.receive(id, quantity, clock()) }

    suspend fun removeStock(id: Uuid, quantity: Int): Result<ProductWithStock, AdminServiceError> =
        changeStock(id) { inventoryRepository.remove(id, quantity, clock()) }

    private suspend fun changeStock(
        id: Uuid,
        change: suspend () -> Result<Unit, InventoryError>
    ): Result<ProductWithStock, AdminServiceError> =
        tryToChangeStock(id, change).publishError()

    private fun <T> Result<T, AdminServiceError>.publishError(): Result<T, AdminServiceError> =
        onErr { error -> _errors.tryEmit(error) }

    private suspend fun tryToChangeStock(
        id: Uuid,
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
            is DomainInvalidProduct -> InvalidProduct(problems)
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
