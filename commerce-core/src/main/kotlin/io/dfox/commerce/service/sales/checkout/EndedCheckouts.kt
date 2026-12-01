package io.dfox.commerce.service.sales.checkout

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getOrThrow
import com.github.michaelbull.result.map
import com.github.michaelbull.result.onErr
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartError
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.sales.cart.CheckoutInProgress
import io.dfox.commerce.domain.sales.checkout.CheckoutError
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.service.inventory.Inventory
import kotlin.jvm.Throws
import kotlin.time.Instant

/**
 * The cart, no longer held by a checkout that has ended, such as one that expired. Expiry needs
 * no timer, so the cart only learns of it when it's next used.
 *
 * Until something records it, a checkout that's due to expire is only expired by the clock, and a
 * request that read the clock just before expiry could still begin paying for it. So the expiry
 * is recorded on the checkout before the cart is let go, which makes such a request fail rather
 * than take money for a cart that has changed. If it began paying first, the cart stays held.
 *
 * @param cart the cart
 * @param cartRepository where carts are saved
 * @param checkoutRepository where checkouts are saved
 * @param inventory the stock the checkout held
 * @param at the time
 * @return the cart, let go if its checkout has ended, or [CheckoutInProgress] if a request began
 * paying for the checkout first, or the [CartError] saving the cart refused with
 * @throws IllegalStateException if the cart and its checkout disagree, which only a bug could
 * cause
 */
internal suspend fun releaseEndedCheckout(
    cart: Cart,
    cartRepository: CartRepository,
    checkoutRepository: CheckoutRepository,
    inventory: Inventory,
    at: Instant
): Result<Cart, CartError> {

    val held = cart.heldCheckout ?: return Ok(cart)
    val checkout = checkoutRepository.findById(held.checkoutId)
        ?: throw CartIsHeldByNonExistantCheckout(cart.id, held.checkoutId)

    when (checkout.statusAt(at)) {
        // Still open, so the cart refuses to change while it's held
        CheckoutStatus.Active, CheckoutStatus.Completing -> return Ok(cart)
        CheckoutStatus.Completed -> throw CheckoutCompletedButStillHoldsCart(checkout.id,cart.id)
        is CheckoutStatus.Ended -> Unit
    }

    if (checkout.isExpiredAt(at)) {
        val expired = checkout.expire(at).getOrThrow { error -> CannotExpireDueCheckout(checkout.id, error) }

        // Another request changed the checkout first, such as by beginning to pay for it
        if (checkoutRepository.save(expired).isErr) {
            return Err(CheckoutInProgress(checkout.id))
        }
    }

    // Releasing again does nothing, so this is also right for stock that the sweep released. An
    // ended checkout never pinned or committed its stock, so nothing else can refuse.
    inventory.release(checkout.reservationId, at).onErr { error ->
        throw CannotReleaseReservationForEndedCheckout(checkout.reservationId, checkout.id, error)
    }

    val ended = held.endCheckout(at)

    return cartRepository.save(ended).map { cart.applyEvent(ended) }
}


/**
 * A cart is held by a checkout that doesn't exist, which only a bug could cause.
 *
 * @property cartId the cart
 * @property checkoutId the checkout it names
 */
data class CartIsHeldByNonExistantCheckout(
    val cartId: CartId,
    val checkoutId: CheckoutId
): IllegalStateException("Cart $cartId is held by checkout $checkoutId, which doesn't exist")


/**
 * A checkout completed but still holds its cart. A checkout checks its cart out before it
 * completes, so only a bug could cause this.
 *
 * @property checkoutId the checkout
 * @property cartId the cart
 */
data class CheckoutCompletedButStillHoldsCart(
    val checkoutId: CheckoutId,
    val cartId: CartId,
): IllegalStateException("Checkout $checkoutId completed but still holds cart $cartId")

/**
 * A checkout that's due to expire refused to, which only a bug could cause.
 *
 * @property checkoutId the checkout
 * @property error why it refused
 */
data class CannotExpireDueCheckout(
    val checkoutId: CheckoutId,
    val error: CheckoutError
): IllegalStateException("Could not expire checkout $checkoutId}, which is due: $error")

/**
 * An ended checkout's stock couldn't be given back. An ended checkout never pinned or committed its
 * stock, so only a bug could cause this.
 *
 * @property reservationId the reservation
 * @property checkoutId the checkout
 * @property error why it couldn't be
 */
data class CannotReleaseReservationForEndedCheckout(
    val reservationId: ReservationId,
    val checkoutId: CheckoutId,
    val error: InventoryError
): IllegalStateException("Could not release $reservationId for ended checkout $checkoutId: $error")