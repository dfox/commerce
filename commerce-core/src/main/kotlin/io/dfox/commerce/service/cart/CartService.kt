package io.dfox.commerce.service.cart

import com.github.michaelbull.result.*
import io.dfox.commerce.service.cart.CartServiceError.CartRefused
import io.dfox.commerce.service.cart.CartServiceError.CartSnapshotFailed
import io.dfox.commerce.service.cart.CartServiceError.CartSnapshotUpdatesFailed
import io.dfox.commerce.service.cart.CartServiceError.InsufficientStock
import io.dfox.commerce.service.cart.CartServiceError.ProductNotFound
import io.dfox.commerce.service.cart.CartServiceError.ProductsNotFound
import io.dfox.commerce.domain.cart.*
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.domain.product.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.time.Instant
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.cart.Cart.CartItem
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

    /** Every product in the cart with what's changed since it was added, or every one of them that's missing */
    suspend fun findCartProducts(cart: Cart): Result<Map<ProductId, CartProduct>, CartServiceError> =
        productRepository.findEvery(cart.productIds)
            .mapError { missing -> ProductsNotFound(cart.id, missing) }
            .map { products ->
                val checkoutPrices = findCheckoutPrices(cart)
                cart.items.associate { item ->
                    val product = products.getValue(item.productId)
                    val price = checkoutPrices[item.productId] ?: product.price
                    item.productId to CartProduct(product, product.changesSince(findAsAdded(item), price))
                }
            }
            .publishError()

    suspend fun findCart(cartId: CartId): Result<Cart, CartServiceError> =
        cartRepository.findCart(cartId).toResultOr { CartRefused(CartNotFound(cartId)) }.publishError()

    /**
     * Records the product's current version on the cart, so it can show what changes later. An
     * unknown product is reported after the cart is found but before the cart's own checks, since
     * the cart needs its version to decide.
     */
    suspend fun addItem(
        cartId: CartId,
        productId: ProductId,
        quantity: Int
    ): Result<Cart, CartServiceError> =
        changeCart(cartId) { cart ->
            productRepository.findById(productId)
                .toResultOr { ProductNotFound(productId) }
                .andThen { product -> cart.addItem(productId, product.version, quantity, clock()).mapError(::CartRefused) }
        }

    suspend fun changeItemQuantity(
        cartId: CartId,
        productId: ProductId,
        quantity: Int
    ): Result<Cart, CartServiceError> =
        changeCart(cartId) { cart -> cart.updateQuantity(productId, quantity, clock()).mapError(::CartRefused) }

    suspend fun removeItem(
        cartId: CartId,
        productId: ProductId
    ): Result<Cart, CartServiceError> =
        changeCart(cartId) { cart -> cart.removeItem(productId, clock()).mapError(::CartRefused) }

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
        change: suspend (cart: Cart) -> Result<CartEvent, CartServiceError>
    ): Result<Cart, CartServiceError> =
        tryToChangeCart(cartId, change).publishError()

    private fun <T> Result<T, CartServiceError>.publishError(): Result<T, CartServiceError> =
        onErr { error -> _errors.tryEmit(error) }

    /** The cart itself refuses a change while a checkout holds it, and its version makes that atomic */
    private suspend fun tryToChangeCart(
        cartId: CartId,
        change: suspend (cart: Cart) -> Result<CartEvent, CartServiceError>
    ): Result<Cart, CartServiceError> =
        cartRepository.findCart(cartId)
            .toResultOr { CartRefused(CartNotFound(cartId)) }
            .andThen { found ->
                releaseEndedCheckout(found, cartRepository, inventoryRepository, clock())
                    .mapError(::CartRefused)
            }
            .andThen { cart ->
                change(cart)
                    .andThen { event -> checkStock(cart, event).map { event } }
                    .andThen { event ->
                        cartRepository.save(event)
                            .map { cart.applyEvent(event) }
                            .mapError(::CartRefused)
                    }
            }

    /**
     * The prices fixed by the checkout holding the cart, if one is still active. These are what the
     * shopper pays, so a later price change isn't one they need to see.
     */
    private suspend fun findCheckoutPrices(cart: Cart): Map<ProductId, Money> =
        inventoryRepository.findActiveReservation(cart.id, clock())
            ?.lines
            ?.associate { line -> line.productId to line.unitPrice }
            .orEmpty()

    /** The product as it was when [item] was added */
    private suspend fun findAsAdded(item: CartItem): Product =
        productRepository.findVersion(item.productId, item.productVersion)
            ?: throw IllegalStateException(
                "Product ${item.productId} has no version ${item.productVersion}, " +
                "although products and their history are never deleted"
            )

    /**
     * Checks that stock covers any increase in quantity. This is advisory because nothing is held:
     * two carts can both pass, and checkout makes the final decision.
     */
    private suspend fun checkStock(cart: Cart, event: CartEvent): Result<Unit, CartServiceError> =
        increaseIn(cart, event)
            ?.let { (productId, quantity) -> checkAvailable(productId, quantity) }
            ?: Ok(Unit)

    /**
     * The product that [event] raises the quantity of, and that quantity, or null if it raises none.
     * A decrease is always allowed, even if the cart holds more than is now available.
     */
    private fun increaseIn(cart: Cart, event: CartEvent): Pair<ProductId, Int>? =
        when (event) {
            is CartItemAdded -> event.productId to event.quantity
            is CartItemQuantityUpdated -> event.productId to event.quantity
            is CartCreated, is CartItemRemoved, is CartCheckoutStarted, is CartCheckoutEnded,
            is CartCheckedOut -> null
        }
            ?.takeIf { (productId, quantity) -> quantity > (cart.findItemByProductId(productId)?.quantity ?: 0) }

    /** Whether [quantity] of the product is available, which it can't be if there's no such product */
    private suspend fun checkAvailable(productId: ProductId, quantity: Int): Result<Unit, CartServiceError> =
        productRepository.findById(productId)
            .toResultOr { ProductNotFound(productId) }
            .andThen { product ->
                val available = findAvailability(setOf(productId)).getValue(productId)
                if (quantity > available) {
                    Err(InsufficientStock(listOf(ProductShortage(productId, product.translations, quantity, available))))
                }
                else {
                    Ok(Unit)
                }
            }
}

