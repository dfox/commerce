package io.dfox.commerce.service.cart

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.cart.Cart
import io.dfox.commerce.domain.cart.CartRepository
import io.dfox.commerce.domain.cart.CartRepositoryError
import io.dfox.commerce.domain.inventory.InventoryRepository
import kotlin.time.Instant

/**
 * The cart, no longer held by a checkout that ended without telling it, such as one that expired.
 * Expiry needs no timer, so the cart only learns of it when it's next used.
 */
internal suspend fun releaseEndedCheckout(
    cart: Cart,
    cartRepository: CartRepository,
    inventoryRepository: InventoryRepository,
    at: Instant
): Result<Cart, CartRepositoryError> {
    val checkoutId = cart.checkoutId
    if (checkoutId == null || inventoryRepository.findActiveReservation(cart.id, at) != null) {
        return Ok(cart)
    }
    // The checkout holds the cart, so ending it can't fail
    val ended = cart.endCheckout(checkoutId, at).unwrap()
    return cartRepository.save(ended).map { cart.applyEvent(ended) }
}
