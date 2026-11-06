package io.dfox.commerce.service

import com.github.michaelbull.result.*
import io.dfox.commerce.domain.*
import kotlinx.coroutines.flow.SharedFlow
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.CartNotFound as RepositoryCartNotFound
import io.dfox.commerce.domain.InvalidQuantity as RepositoryInvalidQuantity
import io.dfox.commerce.domain.ItemNotInCart as RepositoryItemNotInCart
import io.dfox.commerce.domain.QuantityLimitExceeded as RepositoryQuantityLimitExceeded

class CartService(
    private val cartRepository: CartRepository,
    private val productRepository: ProductRepository,
    private val inventoryRepository: InventoryRepository
) {
    val events: SharedFlow<CartEvent> = cartRepository.events

    suspend fun findProducts() = productRepository.findAll()

    /** How many of each product can be bought, which is 0 for a product that has no stock */
    suspend fun findAvailability(ids: Set<Uuid>): Map<Uuid, Int> =
        inventoryRepository.findAvailability(ids, now())

    suspend fun findProductsByIds(ids: Set<Uuid>) = productRepository.findByIds(ids)

    suspend fun findProductById(id: Uuid) = productRepository.findById(id)

    suspend fun findCart(cartId: Uuid): Result<Cart, CartServiceError> =
        cartRepository.findCart(cartId).toResultOr { CartNotFound(cartId) }

    suspend fun addItem(
        cartId: Uuid,
        productId: Uuid,
        quantity: Int
    ): Result<Cart, CartServiceError> =
        changeCart(cartId) { cart -> cart.addItem(productId, quantity, now()) }

    suspend fun changeItemQuantity(
        cartId: Uuid,
        productId: Uuid,
        quantity: Int
    ): Result<Cart, CartServiceError> =
        changeCart(cartId) { cart -> cart.updateQuantity(productId, quantity, now()) }

    suspend fun removeItem(
        cartId: Uuid,
        productId: Uuid
    ): Result<Cart, CartServiceError> =
        changeCart(cartId) { cart -> cart.removeItem(productId, now()) }

    private suspend fun changeCart(
        cartId: Uuid,
        change: (cart: Cart) -> Result<CartEvent, CartError>
    ): Result<Cart, CartServiceError> {
        val cart = cartRepository.findCart(cartId)
            ?: return Err(CartNotFound(cartId))

        if (inventoryRepository.findActiveReservation(cartId, now()) != null) {
            return Err(CheckoutInProgress(cartId))
        }

        return change(cart)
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
            is CartCreated, is CartItemRemoved, is CartCheckedOut -> return Ok(Unit)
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
            Err(InsufficientStock(listOf(ProductShortage(productId, product.name, quantity, available))))
        }
        else {
            Ok(Unit)
        }
    }

    private fun CartError.toServiceError(cartId: Uuid): CartServiceError =
        when (this) {
            is RepositoryInvalidQuantity -> InvalidQuantity(quantity)
            is RepositoryQuantityLimitExceeded -> QuantityLimitExceeded(
                cartId,
                productId,
                existingQuantity,
                requestedQuantity
            )
            is RepositoryItemNotInCart -> ItemNotInCart(cartId, productId)
            is RepositoryCartNotFound -> CartNotFound(cartId)
            is CartVersionConflict -> CartChanged(cartId)
            is CartAlreadyExists ->
                throw IllegalStateException("Cart already exists: $cartId")
        }
}

