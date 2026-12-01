package io.dfox.commerce.domain.sales.order

/** How far a return has got. Each step is recorded on the order once it has really happened. */
sealed interface ReturnStatus {
    /** The order accepted the return, and nothing else has happened yet */
    data object Started : ReturnStatus

    /** The returned items are back in stock */
    data object Restocked : ReturnStatus

    /**
     * The money went back to the card.
     *
     * @property refundId the payment processor's ID for the refund
     */
    data class Refunded(val refundId: String) : ReturnStatus

    /** The processor refused the refund for good, so a person has to sort it out */
    data object RefundFailed : ReturnStatus

    /**
     * Says whether a return at this status has got further than one at another. Refunded and
     * RefundFailed are both the end, so neither is past the other.
     *
     * @param other the other status
     * @return true if this comes after [other]
     */
    fun isPast(other: ReturnStatus): Boolean = step() > other.step()

    private fun step(): Int =
        when (this) {
            Started -> 0
            Restocked -> 1
            is Refunded, RefundFailed -> 2
        }
}
