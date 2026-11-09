package io.dfox.commerce.service.admin

import com.github.michaelbull.result.*
import io.dfox.commerce.service.admin.AdminServiceError.InsufficientStock
import io.dfox.commerce.service.admin.AdminServiceError.InvalidProduct
import io.dfox.commerce.service.admin.AdminServiceError.InventoryRefused
import io.dfox.commerce.service.admin.AdminServiceError.ProductRefused
import io.dfox.commerce.domain.cart.*
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.domain.order.*
import io.dfox.commerce.domain.product.*
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.math.BigDecimal
import kotlin.time.Instant
import io.dfox.commerce.domain.inventory.InsufficientStock as RepositoryInsufficientStock
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.eventFlow
import io.dfox.commerce.service.now

class AdminService(
    private val productRepository: ProductRepository,
    private val inventoryRepository: InventoryRepository,
    private val orderRepository: OrderRepository,
    private val clock: () -> Instant = ::now
) {
    val events: SharedFlow<ProductEvent> = productRepository.events

    private val _errors = eventFlow<AdminServiceError>()

    val errors: SharedFlow<AdminServiceError> = _errors.asSharedFlow()

    suspend fun findProducts(): List<AdminProductView> {
        val products = productRepository.findAll()
        val stock = inventoryRepository.findStock(products.map { it.id }.toSet(), clock())
        return products.map { product -> AdminProductView(product, stock.getValue(product.id)) }
    }

    /** Every order, newest first */
    suspend fun findOrders(): List<Order> = orderRepository.findAll()

    suspend fun createProduct(
        sku: String,
        texts: Map<String, ProductTextInput>,
        price: BigDecimal
    ): Result<AdminProductView, AdminServiceError> =
        Product.create(
            id = ProductId.random(),
            sku,
            texts,
            price,
            createdAt = clock()
        )
            .mapError { errors -> InvalidProduct(errors) }
            .andThen { event ->
                productRepository.save(event)
                    .map { withStock(Product.applyCreate(event)) }
                    .mapError(::ProductRefused)
            }
            .publishError()

    /** [version] is the one that the caller read, so that a stale change can't undo a newer one. */
    suspend fun updateProduct(
        id: ProductId,
        version: Int,
        texts: Map<String, ProductTextInput>,
        price: BigDecimal
    ): Result<AdminProductView, AdminServiceError> =
        tryToUpdateProduct(
            id,
            version,
            texts,
            price
        ).publishError()

    private suspend fun tryToUpdateProduct(
        id: ProductId,
        version: Int,
        texts: Map<String, ProductTextInput>,
        price: BigDecimal
    ): Result<AdminProductView, AdminServiceError> =
        findProduct(id)
            // Checked first, so that fixing a stale form's mistakes doesn't then find it out of date.
            // It's the conflict that saving would find, since the change was made from [version].
            .toErrorIf({ product -> product.version != version }) { product ->
                ProductRefused(ProductVersionConflict(id, product.version, version + 1))
            }
            .andThen { product ->
                product.update(texts, price, clock())
                    .mapError(::InvalidProduct)
                    .andThen { event -> saveUpdate(product, event) }
            }

    /** Saves the change to [product], unless something else changed it since it was read */
    private suspend fun saveUpdate(product: Product, event: ProductUpdated): Result<AdminProductView, AdminServiceError> =
        productRepository.save(event)
            .mapError(::ProductRefused)
            .map { withStock(product.applyEvent(event)) }

    suspend fun receiveStock(id: ProductId, quantity: Int): Result<AdminProductView, AdminServiceError> =
        changeStock(id) { inventoryRepository.receive(id, quantity, clock()) }

    suspend fun removeStock(id: ProductId, quantity: Int): Result<AdminProductView, AdminServiceError> =
        changeStock(id) { inventoryRepository.remove(id, quantity, clock()) }

    private suspend fun changeStock(
        id: ProductId,
        change: suspend () -> Result<Unit, InventoryError>
    ): Result<AdminProductView, AdminServiceError> =
        tryToChangeStock(id, change).publishError()

    private fun <T> Result<T, AdminServiceError>.publishError(): Result<T, AdminServiceError> =
        onErr { error -> _errors.tryEmit(error) }

    private suspend fun tryToChangeStock(
        id: ProductId,
        change: suspend () -> Result<Unit, InventoryError>
    ): Result<AdminProductView, AdminServiceError> =
        // Inventory accepts any ID, because it knows nothing about products
        findProduct(id).andThen { product ->
            change()
                .mapError { error -> stockRefused(product, error) }
                .map { withStock(product) }
        }

    private suspend fun findProduct(id: ProductId): Result<Product, AdminServiceError> =
        productRepository.findById(id).toResultOr { ProductRefused(ProductNotFound(id)) }

    private suspend fun withStock(product: Product): AdminProductView {
        val stock = inventoryRepository.findStock(setOf(product.id), clock())
        return AdminProductView(product, stock.getValue(product.id))
    }

    /** A shortage names the product, so that the message can say which it is */
    private fun stockRefused(product: Product, error: InventoryError): AdminServiceError =
        when (error) {
            is RepositoryInsufficientStock -> InsufficientStock(
                error.shortages.map { shortage ->
                    ProductShortage(
                        productId = shortage.productId,
                        translations = product.translations,
                        requested = shortage.requested,
                        available = shortage.available
                    )
                }
            )
            else -> InventoryRefused(error)
        }

}
