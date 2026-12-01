package io.dfox.commerce.domain.payments.published

import io.dfox.commerce.domain.IntegrationEvent
import io.dfox.commerce.domain.Money

/** What payments tells the other contexts, about the refunds it was asked for */
sealed interface PaymentsIntegrationEvent : IntegrationEvent {
    /** The caller's name for the refund, such as a return's ID, which is also the event's key */
    val reference: String

    override val key: String
        get() = reference
}

/**
 * A refund went through.
 *
 * @property refundId the payment processor's ID for it
 * @property amount how much was refunded
 */
data class RefundSucceeded(
    override val reference: String,
    val refundId: String,
    val amount: Money
): PaymentsIntegrationEvent

/** The card's issuer refused a refund for good, so trying again won't help */
data class RefundRejected(override val reference: String): PaymentsIntegrationEvent
