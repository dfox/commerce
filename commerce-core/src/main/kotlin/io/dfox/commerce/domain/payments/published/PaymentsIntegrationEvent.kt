package io.dfox.commerce.domain.payments.published

import io.dfox.commerce.domain.IntegrationEvent
import io.dfox.commerce.domain.Money

/** What payments tells the other contexts. [reference] is the caller's name for the refund. */
sealed interface PaymentsIntegrationEvent : IntegrationEvent {
    val reference: String

    override val key: String
        get() = reference
}

data class RefundSucceeded(
    override val reference: String,
    val refundId: String,
    val amount: Money
): PaymentsIntegrationEvent

/** The card's issuer refused the refund for good, so trying again won't help */
data class RefundRejected(override val reference: String): PaymentsIntegrationEvent
