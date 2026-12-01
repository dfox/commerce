package io.dfox.commerce.api

/**
 * A request to record that the shopper saw what changed in an item's product.
 *
 * @property productVersion the version of the product the shopper was shown
 */
data class AcknowledgeCartItemChanges(
    val productVersion: Int
)
