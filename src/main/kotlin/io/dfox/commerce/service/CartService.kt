package io.dfox.commerce.service

import com.github.michaelbull.result.*
import io.dfox.commerce.domain.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.slf4j.LoggerFactory
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.CartNotFound as RepositoryCartNotFound
import io.dfox.commerce.domain.InvalidQuantity as RepositoryInvalidQuantity
import io.dfox.commerce.domain.ItemNotInCart as RepositoryItemNotInCart
import io.dfox.commerce.domain.QuantityLimitExceeded as RepositoryQuantityLimitExceeded

class CartService(
    private val cartRepository: CartRepository,
    private val productRepository: ProductRepository
) {
    // Dropping the oldest events means tryEmit never fails, and a slow subscriber
    // misses events rather than holding up a save
    private val _events = MutableSharedFlow<Event>(
        replay = EVENT_REPLAY_SIZE,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    /** Saved events, starting with up to [EVENT_REPLAY_SIZE] recent ones for each new subscriber */
    val events: SharedFlow<Event> = _events.asSharedFlow()

    private val logger = LoggerFactory.getLogger(CartService::class.java)

    init {
        cartRepository.addListener { event -> _events.tryEmit(event) }
    }

    suspend fun findProducts() = productRepository.findAll()

    suspend fun findProductsByIds(ids: Set<Uuid>) = productRepository.findByIds(ids)

    suspend fun findProductById(id: Uuid) = productRepository.findById(id)

    suspend fun findCart(cartId: Uuid): Result<Cart, CartServiceError> {
        val cart = cartRepository.findCart(cartId)

        logger.info("Found cart: $cart")

        return cart.toResultOr { CartNotFound(cartId) }
    }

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

        return change(cart)
            .andThen { event ->
                cartRepository.save(event).map { cart.applyEvent(event) }
            }
            .mapError { error -> error.toServiceError(cartId) }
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

    companion object {
        const val EVENT_REPLAY_SIZE = 5
    }
}

