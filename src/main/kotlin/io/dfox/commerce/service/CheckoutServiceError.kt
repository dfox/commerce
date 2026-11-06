package io.dfox.commerce.service

import io.dfox.commerce.domain.ReservationStatus
import kotlin.time.Instant
import kotlin.uuid.Uuid

sealed interface CheckoutServiceError : ServiceError

data class CartEmpty(val cartId: Uuid): CheckoutServiceError

data class CheckoutNotFound(val checkoutId: Uuid): CheckoutServiceError

/** The checkout has already been committed or released. */
data class CheckoutClosed(val status: ReservationStatus): CheckoutServiceError

data class ReservationExpiryFailed(
    override val createdAt: Instant,
    override val cause: Exception
): ServiceFailure
