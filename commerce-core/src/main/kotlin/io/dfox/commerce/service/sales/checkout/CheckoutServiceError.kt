package io.dfox.commerce.service.sales.checkout

import io.dfox.commerce.domain.sales.cart.CartError
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.CheckoutError
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.InsufficientStock
import kotlin.time.Instant
import io.dfox.commerce.domain.inventory.InsufficientStock as RepositoryInsufficientStock

/**
 * What the checkout service can't do. What the cart, the checkout or the payment processor refused
 * is passed on as it was, and the rest are what only the service knows, such as a cart with nothing
 * in it.
 */
sealed interface CheckoutServiceError : ServiceError {
    /** The cart refused to be held or let go, or wasn't found, as the domain reports it */
    data class CartRefused(val error: CartError): CheckoutServiceError

    /** The checkout refused the change, or wasn't found, as the domain reports it */
    data class CheckoutRefused(val error: CheckoutError): CheckoutServiceError

    /** The payment didn't go through, so nothing was taken and the checkout is still active */
    data class PaymentRefused(val error: PaymentError): CheckoutServiceError

    data class CartEmpty(val cartId: CartId): CheckoutServiceError

    /**
     * Another request is starting a checkout of the cart and holds its stock, but hasn't recorded
     * the checkout yet
     */
    data class CheckoutStarting(val cartId: CartId): CheckoutServiceError

    /** Unlike the domain's, this names each product, so that the message can say which it is */
    data class InsufficientStock(val shortages: List<ProductShortage>): CheckoutServiceError

    /**
     * Products in the cart are gone, which is found before anything is reserved or taken. A
     * checkout that was being completed is still active.
     */
    data class ProductsNotFound(val cartId: CartId, val productIds: Set<ProductId>): CheckoutServiceError

    /**
     * The processor took money for a checkout that isn't being paid for, which only a completing
     * one can be, so the money was taken for nothing, and a person has to refund it
     */
    data class PaidCheckoutNotCompleting(val checkoutId: CheckoutId, val status: CheckoutStatus): CheckoutServiceError

    data class CheckoutExpiryFailed(
        override val createdAt: Instant,
        override val cause: Exception
    ): ServiceFailure, CheckoutServiceError

    data class CompletionRecoveryFailed(
        override val createdAt: Instant,
        override val cause: Exception
    ): ServiceFailure, CheckoutServiceError
}

/** [products] holds every product in the checkout, which includes every short one */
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
