package io.dfox.commerce.domain.sales.order

/** How far a return has got. Each step is recorded on the order once it has really happened. */
sealed interface ReturnStatus {
    /** The order accepted the return, and nothing else has happened yet */
    data object Started : ReturnStatus

    /** The returned items are back in stock */
    data object Restocked : ReturnStatus

    /** The money went back to the card under [refundId] */
    data class Refunded(val refundId: String) : ReturnStatus

    /** The processor refused the refund for good, so a person has to sort it out */
    data object RefundFailed : ReturnStatus
}
