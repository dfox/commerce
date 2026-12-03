package io.dfox.commerce.domain.sales.cart

import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.shopper.ShopperId
import kotlin.time.Instant


/** Why a cart refused a command */
sealed interface CartError : DomainError

/**
 * A quantity was below one, or above [Cart.MAX_QUANTITY].
 *
 * @property quantity the quantity asked for
 */
data class InvalidQuantity(val quantity: Int): CartError

/**
 * Adding to an item would take its quantity past [Cart.MAX_QUANTITY].
 *
 * @property productId the item's product
 * @property existingQuantity how many the cart already has
 * @property requestedQuantity how many more were asked for
 */
data class QuantityLimitExceeded(
    val productId: ProductId,
    val existingQuantity: Int,
    val requestedQuantity: Int
): CartError

/**
 * A command was for a product the cart doesn't have.
 *
 * @property productId the product
 */
data class ItemNotInCart(val productId: ProductId): CartError

/**
 * An item can only move on to a later version of its product.
 *
 * @property productId the item's product
 * @property currentVersion the version the item records now
 * @property requestedVersion the version asked for, which isn't later than [currentVersion]
 */
data class ProductVersionNotNewer(
    val productId: ProductId,
    val currentVersion: Int,
    val requestedVersion: Int
): CartError

/**
 * A checkout holds the cart, so it can't change until that checkout ends.
 *
 * @property checkoutId the checkout holding it
 */
data class CheckoutInProgress(val checkoutId: CheckoutId): CartError

/**
 * The cart changed too recently to expire.
 *
 * @property cartId the cart's ID
 * @property expiresAt the earliest it can expire, if nothing changes it before then
 */
data class CartNotExpired(val cartId: CartId, val expiresAt: Instant): CartError


/**
 * The cart already belongs to the shopper it was to move to.
 *
 * @property cartId the cart's ID
 * @property owner its owner
 */
data class CartAlreadyOwned(val cartId: CartId, val owner: ShopperId): CartError

/**
 * The cart's items were merged into this one already.
 *
 * @property cartId the cart that was merged
 */
data class CartAlreadyMerged(val cartId: CartId): CartError
