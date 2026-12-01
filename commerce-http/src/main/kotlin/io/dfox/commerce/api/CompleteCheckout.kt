package io.dfox.commerce.api

/**
 * A request to pay for a checkout.
 *
 * @property paymentMethod a token from the payment processor, standing for the shopper's card
 */
data class CompleteCheckout(
    val paymentMethod: String
)
