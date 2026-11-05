package io.dfox.commerce.service

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapError
import com.github.michaelbull.result.toResultOr
import io.dfox.commerce.domain.Cart
import io.dfox.commerce.domain.CartAlreadyExists
import io.dfox.commerce.domain.CartError
import io.dfox.commerce.domain.CartEvent
import io.dfox.commerce.domain.CartNotFound
import io.dfox.commerce.domain.CartRepository
import io.dfox.commerce.domain.CartVersionConflict
import io.dfox.commerce.domain.InvalidQuantity
import io.dfox.commerce.domain.ItemNotInCart
import io.dfox.commerce.domain.QuantityLimitExceeded
import io.dfox.commerce.domain.now
import org.slf4j.LoggerFactory
import kotlin.uuid.Uuid

class CartService(private val cartRepository: CartRepository) {

    private val logger = LoggerFactory.getLogger(CartService::class.java)

    suspend fun findCart(cartId: Uuid): Result<Cart, CartServiceError> {
        val cart = cartRepository.findCart(cartId)

        logger.info("Found cart: $cart")

        return cart.toResultOr { CartServiceError.CartNotFound(cartId) }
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
            ?: return Err(CartServiceError.CartNotFound(cartId))

        return change(cart)
            .andThen { event ->
                cartRepository.save(event).map { cart.applyEvent(event) }
            }
            .mapError { error -> error.toServiceError(cartId) }
    }

    private fun CartError.toServiceError(cartId: Uuid): CartServiceError =
        when (this) {
            is InvalidQuantity -> CartServiceError.InvalidQuantity(quantity)
            is QuantityLimitExceeded -> CartServiceError.QuantityLimitExceeded(
                cartId,
                productId,
                existingQuantity,
                requestedQuantity
            )
            is ItemNotInCart -> CartServiceError.ItemNotInCart(cartId, productId)
            is CartNotFound -> CartServiceError.CartNotFound(cartId)
            // The event was valid for the cart we read, so the cart has changed since
            is CartVersionConflict -> CartServiceError.CartChanged(cartId)
            is CartAlreadyExists ->
                throw IllegalStateException("Cart already exists: $cartId")
        }
}

sealed interface CartServiceError {
    data class CartNotFound(val cartId: Uuid): CartServiceError

    data class ItemNotInCart(val cartId: Uuid, val productId: Uuid): CartServiceError

    data class InvalidQuantity(val quantity: Int): CartServiceError

    data class QuantityLimitExceeded(
        val cartId: Uuid,
        val productId: Uuid,
        val existingQuantity: Int,
        val requestedQuantity: Int
    ): CartServiceError

    data class CartChanged(val cartId: Uuid): CartServiceError
}
