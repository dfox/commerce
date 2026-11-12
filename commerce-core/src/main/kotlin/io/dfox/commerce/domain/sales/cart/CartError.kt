package io.dfox.commerce.domain.sales.cart

import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutId
import kotlin.time.Instant


sealed interface CartError : DomainError

data class InvalidQuantity(val quantity: Int): CartError

data class QuantityLimitExceeded(
    val productId: ProductId,
    val existingQuantity: Int,
    val requestedQuantity: Int
): CartError

data class ItemNotInCart(val productId: ProductId): CartError

/** The item already records [currentVersion] of the product, which [requestedVersion] isn't later than */
data class ProductVersionNotNewer(
    val productId: ProductId,
    val currentVersion: Int,
    val requestedVersion: Int
): CartError

/** A checkout holds the cart, so its items can't change until that checkout ends */
data class CheckoutInProgress(val checkoutId: CheckoutId): CartError

/** The cart changed too recently to expire before [expiresAt] */
data class CartNotExpired(val cartId: CartId, val expiresAt: Instant): CartError
