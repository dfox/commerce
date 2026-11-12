package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.sales.cart.CartError
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.time.Instant
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure

/**
 * What the cart service can't do. What the cart itself refused is passed on as it was, and the
 * rest are what only the service knows, such as whether there's enough stock.
 */
sealed interface CartServiceError : ServiceError {
    /** The cart refused the change, or wasn't found, as the domain reports it */
    data class CartRefused(val error: CartError): CartServiceError

    data class ProductNotFound(val productId: ProductId): CartServiceError

    /** The product has no [productVersion] yet, so the shopper can't have seen it */
    data class ProductVersionNotFound(val productId: ProductId, val productVersion: Int): CartServiceError

    data class InsufficientStock(val shortages: List<ProductShortage>): CartServiceError

    /** Products that the cart holds are gone, unlike [ProductNotFound], which is one being added */
    data class ProductsNotFound(val cartId: CartId, val productIds: Set<ProductId>): CartServiceError

    data class CartSnapshotFailed(
        override val createdAt: Instant,
        val cartId: CartId,
        override val cause: Exception
    ): ServiceFailure, CartServiceError

    data class CartSnapshotUpdatesFailed(
        override val createdAt: Instant,
        override val cause: Exception
    ): ServiceFailure, CartServiceError

    data class CartExpiryFailed(
        override val createdAt: Instant,
        override val cause: Exception
    ): ServiceFailure, CartServiceError
}
