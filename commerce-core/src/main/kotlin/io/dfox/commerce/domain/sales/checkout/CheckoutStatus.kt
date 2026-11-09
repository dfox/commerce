package io.dfox.commerce.domain.sales.checkout

/** Why a checkout ended without a sale */
enum class EndReason {
    CANCELLED,
    EXPIRED,
    CART_CHANGED
}

sealed interface CheckoutStatus {
    data object Active : CheckoutStatus

    /**
     * Payment and the cart update are in progress, so the checkout can't expire or be cancelled. A
     * payment that doesn't go through makes it active again.
     */
    data object Completing : CheckoutStatus

    data object Completed : CheckoutStatus

    data class Ended(val reason: EndReason) : CheckoutStatus
}
