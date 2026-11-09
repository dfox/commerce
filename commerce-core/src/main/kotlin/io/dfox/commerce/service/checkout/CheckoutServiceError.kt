package io.dfox.commerce.service.checkout

import io.dfox.commerce.domain.cart.CartError
import io.dfox.commerce.domain.cart.CartId
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.payment.PaymentError
import io.dfox.commerce.domain.product.Product
import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure
import io.dfox.commerce.service.checkout.CheckoutServiceError.InsufficientStock
import kotlin.time.Instant
import io.dfox.commerce.domain.inventory.InsufficientStock as RepositoryInsufficientStock

/**
 * What the checkout service can't do. What the cart, the stock or the payment processor refused is
 * passed on as it was, and the rest are what only the service knows, such as a cart with nothing in
 * it.
 */
sealed interface CheckoutServiceError : ServiceError {
    /** The cart refused to be held or let go, or wasn't found, as the domain reports it */
    data class CartRefused(val error: CartError): CheckoutServiceError

    /** The checkout's reservation refused the change, or wasn't found, as the domain reports it */
    data class InventoryRefused(val error: InventoryError): CheckoutServiceError

    /** The payment didn't go through, so nothing was taken and the checkout is still active */
    data class PaymentRefused(val error: PaymentError): CheckoutServiceError

    data class CartEmpty(val cartId: CartId): CheckoutServiceError

    /** Unlike the domain's, this names each product, so that the message can say which it is */
    data class InsufficientStock(val shortages: List<ProductShortage>): CheckoutServiceError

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
                productId = shortage.productId,
                translations = products.getValue(shortage.productId).translations,
                requested = shortage.requested,
                available = shortage.available
            )
        }
    )
