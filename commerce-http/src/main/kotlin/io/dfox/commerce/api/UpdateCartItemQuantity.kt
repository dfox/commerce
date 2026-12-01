package io.dfox.commerce.api

/**
 * A request to set how many of a product the cart holds.
 *
 * @property quantity how many
 */
data class UpdateCartItemQuantity(
    val quantity: Int
)
