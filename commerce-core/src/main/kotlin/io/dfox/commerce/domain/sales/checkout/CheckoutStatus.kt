package io.dfox.commerce.domain.sales.checkout

/** Why a checkout ended without a sale */
enum class EndReason {
    /** The shopper cancelled it */
    CANCELLED,

    /** It ran out of time */
    EXPIRED,

    /** It couldn't hold its cart, because the cart changed after it was read */
    CART_CHANGED
}

/** How far a checkout has got */
sealed interface CheckoutStatus {
    /** Waiting for the shopper to pay, until it runs out of time */
    data object Active : CheckoutStatus

    /**
     * Payment and the cart update are in progress, so the checkout can't expire or be cancelled. A
     * payment that doesn't go through makes it active again.
     */
    data object Completing : CheckoutStatus

    /** Paid for, with its items bought */
    data object Completed : CheckoutStatus

    /**
     * Ended without a sale.
     *
     * @property reason why
     */
    data class Ended(val reason: EndReason) : CheckoutStatus
}
