package io.dfox.commerce.api

import kotlin.uuid.Uuid

/**
 * A request to put a product in the cart, or more of one it holds.
 *
 * @property productId the product
 * @property quantity how many
 */
data class AddCartItem(
    val productId: Uuid,
    val quantity: Int
)
