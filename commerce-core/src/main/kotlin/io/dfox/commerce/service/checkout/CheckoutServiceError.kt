package io.dfox.commerce.service.checkout

import io.dfox.commerce.domain.cart.*
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.domain.payment.*
import io.dfox.commerce.domain.product.*
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure
import io.dfox.commerce.service.checkout.CheckoutServiceError.CartChanged
import io.dfox.commerce.service.checkout.CheckoutServiceError.CartNotFound
import io.dfox.commerce.service.checkout.CheckoutServiceError.CheckoutClosed
import io.dfox.commerce.service.checkout.CheckoutServiceError.CheckoutInProgress
import io.dfox.commerce.service.checkout.CheckoutServiceError.CheckoutNotFound
import io.dfox.commerce.service.checkout.CheckoutServiceError.InsufficientStock
import io.dfox.commerce.service.checkout.CheckoutServiceError.InvalidPaymentMethod
import io.dfox.commerce.service.checkout.CheckoutServiceError.PaymentDeclined
import io.dfox.commerce.service.checkout.CheckoutServiceError.PaymentUnavailable
import kotlin.time.Instant
import io.dfox.commerce.domain.cart.CartNotFound as RepositoryCartNotFound
import io.dfox.commerce.domain.cart.CheckoutInProgress as CartCheckoutInProgress
import io.dfox.commerce.domain.inventory.InsufficientStock as RepositoryInsufficientStock
import io.dfox.commerce.domain.inventory.StockLimitExceeded as RepositoryStockLimitExceeded
import io.dfox.commerce.domain.payment.InvalidPaymentMethod as ProcessorInvalidPaymentMethod
import io.dfox.commerce.domain.payment.PaymentDeclined as ProcessorPaymentDeclined
import io.dfox.commerce.domain.payment.PaymentUnavailable as ProcessorPaymentUnavailable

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

/** [products] holds every product in the reservation, which includes every short one */
internal fun RepositoryInsufficientStock.toServiceError(products: Map<ProductId, Product>): InsufficientStock =
    InsufficientStock(
        shortages.map { shortage ->
            ProductShortage(
                shortage.productId,
                products.getValue(shortage.productId).translations,
                shortage.requested,
                shortage.available
            )
        }
    )

internal fun CartError.toServiceError(cartId: CartId): CheckoutServiceError =
    when (this) {
        is CartCheckoutInProgress -> CheckoutInProgress(cartId)
        is CartVersionConflict -> CartChanged(cartId)
        is RepositoryCartNotFound -> CartNotFound(cartId)
        is CartAlreadyExists, is InvalidQuantity, is QuantityLimitExceeded, is ItemNotInCart ->
            throw IllegalStateException("Unexpected error for cart $cartId: $this")
    }

internal fun PaymentError.toServiceError(checkoutId: ReservationId): CheckoutServiceError =
    when (this) {
        is ProcessorPaymentDeclined -> PaymentDeclined(checkoutId, reason)
        is ProcessorInvalidPaymentMethod -> InvalidPaymentMethod(checkoutId, token)
        ProcessorPaymentUnavailable -> PaymentUnavailable(checkoutId)
        is AuthorizationNotFound, is AuthorizationClosed ->
            throw IllegalStateException("Unexpected payment error for checkout $checkoutId: $this")
    }

internal fun InventoryError.toServiceError(cartId: CartId): CheckoutServiceError =
    when (this) {
        is ReservationNotFound -> CheckoutNotFound(reservationId)
        is ReservationClosed -> CheckoutClosed(status)
        is ReservationInProgress -> CheckoutInProgress(cartId)
        is ActiveReservationExists,
        is RepositoryInsufficientStock,
        is InvalidStockQuantity,
        is RepositoryStockLimitExceeded ->
            throw IllegalStateException("Unexpected error for cart $cartId: $this")
    }
