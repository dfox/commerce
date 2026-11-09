package io.dfox.commerce.service.cart

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getOrElse
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.cart.Cart
import io.dfox.commerce.domain.cart.CartError
import io.dfox.commerce.domain.cart.CartRepository
import io.dfox.commerce.domain.cart.CheckoutInProgress
import io.dfox.commerce.domain.inventory.ActiveReservationExists
import io.dfox.commerce.domain.inventory.InsufficientStock
import io.dfox.commerce.domain.inventory.InvalidStockQuantity
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.ReservationClosed
import io.dfox.commerce.domain.inventory.ReservationInProgress
import io.dfox.commerce.domain.inventory.ReservationNotFound
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.inventory.StockLimitExceeded
import kotlin.time.Instant

/**
 * The cart, no longer held by a checkout that ended without telling it, such as one that expired.
 * Expiry needs no timer, so the cart only learns of it when it's next used.
 *
 * Until something releases it, an expired reservation is only expired by the clock, and a request
 * that read the clock just before expiry could still begin completing it. So the reservation is
 * released before the cart is let go, which makes such a request fail rather than take money for
 * a cart that has changed. If it began completing first, the cart stays held.
 */
internal suspend fun releaseEndedCheckout(
    cart: Cart,
    cartRepository: CartRepository,
    inventoryRepository: InventoryRepository,
    at: Instant
): Result<Cart, CartError> {
    val held = cart.heldCheckout
    if (held == null || inventoryRepository.findActiveReservation(cart.id, at) != null) {
        return Ok(cart)
    }
    // Releasing again does nothing, so this is also right for a checkout that was cancelled
    val _ = inventoryRepository.release(held.reservationId, ReleaseReason.EXPIRED, at).getOrElse { error ->
        return when (error) {
            is ReservationInProgress -> Err(CheckoutInProgress(held.reservationId))
            // A checkout lets go of its cart before committing, so it can't be committed and still hold it
            is ReservationClosed, is ReservationNotFound, is ActiveReservationExists, is InsufficientStock,
            is InvalidStockQuantity, is StockLimitExceeded, is StockAlreadyReturned ->
                throw IllegalStateException("Could not release ${held.reservationId}, which holds cart ${cart.id}: $error")
        }
    }
    val ended = held.endCheckout(at)
    return cartRepository.save(ended).map { cart.applyEvent(ended) }
}
