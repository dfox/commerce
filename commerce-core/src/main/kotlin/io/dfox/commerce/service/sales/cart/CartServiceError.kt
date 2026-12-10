package io.dfox.commerce.service.sales.cart

import io.dfox.commerce.domain.sales.cart.CartError
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.shopper.ShopperError
import io.dfox.commerce.domain.sales.shopper.ShopperId
import kotlin.time.Instant
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure

/**
 * What the cart service can't do. What the cart itself refused is passed on as it was, and the
 * rest are what only the service knows, such as whether there's enough stock.
 */
sealed interface CartServiceError : ServiceError {
    /**
     * The cart refused the change, or wasn't found, as the domain reports it.
     *
     * @property error why
     */
    data class CartRefused(val error: CartError): CartServiceError

    /**
     * The shopper refused to take the cart, as the domain reports it, such as when another request
     * gave them a cart first.
     *
     * @property error why
     */
    data class ShopperRefused(val error: ShopperError): CartServiceError

    /**
     * The shopper has no cart, because they never made one or theirs expired.
     *
     * @property shopperId the shopper
     */
    data class NoCart(val shopperId: ShopperId): CartServiceError

    /**
     * A product asked for doesn't exist.
     *
     * @property productId the product
     */
    data class ProductNotFound(val productId: ProductId): CartServiceError

    /**
     * The product hasn't reached a version yet, so the shopper can't have seen it.
     *
     * @property productId the product
     * @property productVersion the version asked for
     */
    data class ProductVersionNotFound(val productId: ProductId, val productVersion: Int): CartServiceError

    /**
     * There isn't enough of a product for the quantity asked for.
     *
     * @property shortages each product that's short, with how many were asked for and are available
     */
    data class InsufficientStock(val shortages: List<ProductShortage>): CartServiceError {
        /**
         * Makes the error from each shortage.
         *
         * @param shortages each product that's short
         */
        constructor(vararg shortages: ProductShortage): this(shortages.toList())
    }

    /**
     * Products that the cart holds are gone, unlike [ProductNotFound], which is one being added.
     *
     * @property cartId the cart
     * @property productIds each product it holds that's gone
     */
    data class ProductsNotFound(val cartId: CartId, val productIds: Set<ProductId>): CartServiceError

    /** A run of [CartService.expireCarts] failed, and the next will try again */
    data class CartExpiryFailed(
        override val createdAt: Instant,
        override val cause: Exception
    ): ServiceFailure, CartServiceError

    /**
     * A shopper whose cart had gone couldn't be removed, and is left, since their cart has gone
     * either way.
     *
     * @property shopperId the shopper
     */
    data class ShopperLeaveFailed(
        override val createdAt: Instant,
        val shopperId: ShopperId,
        override val cause: Exception
    ): ServiceFailure, CartServiceError
}
