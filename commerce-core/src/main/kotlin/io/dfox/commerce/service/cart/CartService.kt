package io.dfox.commerce.service.cart

import com.github.michaelbull.result.*
import io.dfox.commerce.service.cart.CartServiceError.CartChanged
import io.dfox.commerce.service.cart.CartServiceError.CartNotFound
import io.dfox.commerce.service.cart.CartServiceError.CartSnapshotFailed
import io.dfox.commerce.service.cart.CartServiceError.CartSnapshotUpdatesFailed
import io.dfox.commerce.service.cart.CartServiceError.CheckoutInProgress
import io.dfox.commerce.service.cart.CartServiceError.InsufficientStock
import io.dfox.commerce.service.cart.CartServiceError.InvalidQuantity
import io.dfox.commerce.service.cart.CartServiceError.ItemNotInCart
import io.dfox.commerce.service.cart.CartServiceError.ProductNotFound
import io.dfox.commerce.service.cart.CartServiceError.ProductsNotFound
import io.dfox.commerce.service.cart.CartServiceError.QuantityLimitExceeded
import io.dfox.commerce.domain.cart.*
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.domain.product.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.time.Instant
import io.dfox.commerce.domain.cart.CartNotFound as RepositoryCartNotFound
import io.dfox.commerce.domain.cart.CheckoutInProgress as CartCheckoutInProgress
import io.dfox.commerce.domain.cart.InvalidQuantity as RepositoryInvalidQuantity
import io.dfox.commerce.domain.cart.ItemNotInCart as RepositoryItemNotInCart
import io.dfox.commerce.domain.cart.QuantityLimitExceeded as RepositoryQuantityLimitExceeded
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.eventFlow
import io.dfox.commerce.service.findEvery
import io.dfox.commerce.service.now

class CartService(
    private val cartRepository: CartRepository,
    private val productRepository: ProductRepository,
    private val inventoryRepository: InventoryRepository,
    private val clock: () -> Instant = ::now
) {
    val events: SharedFlow<CartEvent> = cartRepository.events

    private val _errors = eventFlow<CartServiceError>()

    val errors: SharedFlow<CartServiceError> = _errors.asSharedFlow()

    private val _serviceEvents = eventFlow<CartServiceEvent>()

    val serviceEvents: SharedFlow<CartServiceEvent> = _serviceEvents.asSharedFlow()

    suspend fun findProducts() = productRepository.findAll()

    suspend fun findAvailability(ids: Set<ProductId>): Map<ProductId, Int> =
        inventoryRepository.findAvailability(ids, clock())

    /** Every product in the cart, for showing it, or every one of them that's missing */
    suspend fun findCartProducts(cart: Cart): Result<Map<ProductId, Product>, CartServiceError> =
        productRepository.findEvery(cart.items.map { it.productId }.toSet())
            .mapError { missing -> ProductsNotFound(cart.id, missing) }
            .publishError()

    suspend fun findCart(cartId: CartId): Result<Cart, CartServiceError> =
        cartRepository.findCart(cartId).toResultOr { CartNotFound(cartId) }.publishError()

    suspend fun addItem(
        cartId: CartId,
        productId: ProductId,
        quantity: Int
    ): Result<Cart, CartServiceError> =
        changeCart(cartId) { cart -> cart.addItem(productId, quantity, clock()) }

    suspend fun changeItemQuantity(
        cartId: CartId,
        productId: ProductId,
        quantity: Int
    ): Result<Cart, CartServiceError> =
        changeCart(cartId) { cart -> cart.updateQuantity(productId, quantity, clock()) }

    suspend fun removeItem(
        cartId: CartId,
        productId: ProductId
    ): Result<Cart, CartServiceError> =
        changeCart(cartId) { cart -> cart.removeItem(productId, clock()) }

    /**
     * Brings the cart snapshots up to date. Reads are still correct with old snapshots, so a
     * failure is reported rather than thrown, and the next run tries again. What happened is
     * published as well as returned.
     */
    suspend fun updateSnapshots(): List<ServiceEvent> {
        val at = clock()
        return try {
            val updates = cartRepository.updateSnapshots()
            val updated = if (updates.updated > 0) listOf(CartSnapshotsUpdated(at, updates.updated)) else emptyList()
            val failed = updates.failures.map { (cartId, e) -> CartSnapshotFailed(at, cartId, e) }
            updated.forEach { event ->
                val _ = _serviceEvents.tryEmit(event)
            }
            failed.forEach { error ->
                val _ = _errors.tryEmit(error)
            }
            updated + failed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failed = CartSnapshotUpdatesFailed(at, e)
            val _ = _errors.tryEmit(failed)
            listOf(failed)
        }
    }

    private suspend fun changeCart(
        cartId: CartId,
        change: (cart: Cart) -> Result<CartEvent, CartError>
    ): Result<Cart, CartServiceError> =
        tryToChangeCart(cartId, change).publishError()

    private fun <T> Result<T, CartServiceError>.publishError(): Result<T, CartServiceError> =
        onErr { error -> _errors.tryEmit(error) }

    /** The cart itself refuses a change while a checkout holds it, and its version makes that atomic */
    private suspend fun tryToChangeCart(
        cartId: CartId,
        change: (cart: Cart) -> Result<CartEvent, CartError>
    ): Result<Cart, CartServiceError> =
        cartRepository.findCart(cartId)
            .toResultOr { CartNotFound(cartId) }
            .andThen { found ->
                releaseEndedCheckout(found, cartRepository, inventoryRepository, clock())
                    .mapError { error -> error.toServiceError(cartId) }
            }
            .andThen { cart ->
                change(cart)
                    .mapError { error -> error.toServiceError(cartId) }
                    .andThen { event -> checkStock(cart, event).map { event } }
                    .andThen { event ->
                        cartRepository.save(event)
                            .map { cart.applyEvent(event) }
                            .mapError { error -> error.toServiceError(cartId) }
                    }
            }

    /**
     * Checks that stock covers any increase in quantity. This is advisory because nothing is held:
     * two carts can both pass, and checkout makes the final decision.
     */
    private suspend fun checkStock(cart: Cart, event: CartEvent): Result<Unit, CartServiceError> {
        val (productId, quantity) = when (event) {
            is CartItemAdded -> event.productId to event.quantity
            is CartItemQuantityUpdated -> event.productId to event.quantity
            is CartCreated, is CartItemRemoved, is CartCheckoutStarted, is CartCheckoutEnded,
            is CartCheckedOut -> return Ok(Unit)
        }

        // A decrease is always allowed, even if the cart holds more than is now available
        val existingQuantity = cart.findItemByProductId(productId)?.quantity ?: 0
        if (quantity <= existingQuantity) {
            return Ok(Unit)
        }

        val product = productRepository.findById(productId)
            ?: return Err(ProductNotFound(productId))
        val available = findAvailability(setOf(productId)).getValue(productId)

        return if (quantity > available) {
            Err(InsufficientStock(listOf(ProductShortage(productId, product.translations, quantity, available))))
        }
        else {
            Ok(Unit)
        }
    }

    private fun CartError.toServiceError(cartId: CartId): CartServiceError =
        when (this) {
            is RepositoryInvalidQuantity -> InvalidQuantity(quantity)
            is RepositoryQuantityLimitExceeded -> QuantityLimitExceeded(
                cartId,
                productId,
                existingQuantity,
                requestedQuantity
            )
            is RepositoryItemNotInCart -> ItemNotInCart(cartId, productId)
            is CartCheckoutInProgress -> CheckoutInProgress(cartId)
            is RepositoryCartNotFound -> CartNotFound(cartId)
            is CartVersionConflict -> CartChanged(cartId)
            is CartAlreadyExists ->
                throw IllegalStateException("Cart already exists: $cartId")
        }
}

