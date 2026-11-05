package io.dfox.commerce.service

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapError
import com.github.michaelbull.result.toResultOr
import io.dfox.commerce.domain.Cart
import io.dfox.commerce.domain.CartNotFound as RepositoryCartNotFound
import io.dfox.commerce.domain.CartAlreadyExists
import io.dfox.commerce.domain.CartError
import io.dfox.commerce.domain.CartEvent
import io.dfox.commerce.domain.CartRepository
import io.dfox.commerce.domain.CartVersionConflict
import io.dfox.commerce.domain.ProductRepository
import io.dfox.commerce.domain.InvalidQuantity as RepositoryInvalidQuantity
import io.dfox.commerce.domain.ItemNotInCart as RepositoryItemNotInCart
import io.dfox.commerce.domain.QuantityLimitExceeded as RepositoryQuantityLimitExceeded
import io.dfox.commerce.domain.now
import org.slf4j.LoggerFactory
import kotlin.uuid.Uuid

class CartService(
    private val cartRepository: CartRepository,
    private val productRepository: ProductRepository
) {
    private val logger = LoggerFactory.getLogger(CartService::class.java)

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
}

