package io.dfox.commerce.service

import io.dfox.commerce.domain.ReservationStatus
import kotlin.uuid.Uuid

sealed interface CheckoutServiceError

data class CartEmpty(val cartId: Uuid): CheckoutServiceError

data class CheckoutNotFound(val checkoutId: Uuid): CheckoutServiceError

/** The checkout has already been committed or released. */
data class CheckoutClosed(val status: ReservationStatus): CheckoutServiceError
