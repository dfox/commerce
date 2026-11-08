package io.dfox.commerce.service

import io.dfox.commerce.domain.DeclineReason
import io.dfox.commerce.domain.ReservationStatus
import kotlin.time.Instant
import kotlin.uuid.Uuid

sealed interface CheckoutServiceError : ServiceError {
    data class CartNotFound(val cartId: Uuid): CheckoutServiceError

    data class CartEmpty(val cartId: Uuid): CheckoutServiceError

    data class CartChanged(val cartId: Uuid): CheckoutServiceError

    data class CheckoutNotFound(val checkoutId: Uuid): CheckoutServiceError

    data class CheckoutClosed(val status: ReservationStatus): CheckoutServiceError

    data class CheckoutInProgress(val cartId: Uuid): CheckoutServiceError

    data class InsufficientStock(val shortages: List<ProductShortage>): CheckoutServiceError

    /** The checkout is still active, so the shopper can try another card */
    data class PaymentDeclined(val checkoutId: Uuid, val reason: DeclineReason): CheckoutServiceError

    data class InvalidPaymentMethod(val checkoutId: Uuid, val token: String): CheckoutServiceError

    /** The checkout is still active, so completing it can be tried again */
    data class PaymentUnavailable(val checkoutId: Uuid): CheckoutServiceError

    data class ReservationExpiryFailed(
        override val createdAt: Instant,
        override val cause: Exception
    ): ServiceFailure, CheckoutServiceError
}
