package io.dfox.commerce.service.checkout

import io.dfox.commerce.domain.cart.CartId
import io.dfox.commerce.domain.inventory.ReservationId
import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.payment.DeclineReason
import io.dfox.commerce.domain.inventory.ReservationStatus
import kotlin.time.Instant
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure

sealed interface CheckoutServiceError : ServiceError {
    data class CartNotFound(val cartId: CartId): CheckoutServiceError

    data class CartEmpty(val cartId: CartId): CheckoutServiceError

    data class CartChanged(val cartId: CartId): CheckoutServiceError

    data class CheckoutNotFound(val checkoutId: ReservationId): CheckoutServiceError

    data class CheckoutClosed(val status: ReservationStatus): CheckoutServiceError

    data class CheckoutInProgress(val cartId: CartId): CheckoutServiceError

    data class InsufficientStock(val shortages: List<ProductShortage>): CheckoutServiceError

    /** The checkout is still active, so the shopper can try another card */
    data class PaymentDeclined(val checkoutId: ReservationId, val reason: DeclineReason): CheckoutServiceError

    data class InvalidPaymentMethod(val checkoutId: ReservationId, val token: String): CheckoutServiceError

    /** The checkout is still active, so completing it can be tried again */
    data class PaymentUnavailable(val checkoutId: ReservationId): CheckoutServiceError

    /**
     * Products in the cart are gone, which is found before anything is reserved or taken. A
     * checkout that was being completed is still active.
     */
    data class ProductsNotFound(val cartId: CartId, val productIds: Set<ProductId>): CheckoutServiceError

    data class ReservationExpiryFailed(
        override val createdAt: Instant,
        override val cause: Exception
    ): ServiceFailure, CheckoutServiceError
}
