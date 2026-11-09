package io.dfox.commerce.domain.payments

import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.Money

/** Why the card's issuer refused a payment, which the shopper can act on by using another card */
enum class DeclineReason {
    CARD_DECLINED,
    INSUFFICIENT_FUNDS,
    EXPIRED_CARD,
    PROCESSING_ERROR
}

sealed interface PaymentError : DomainError

data class PaymentDeclined(val reason: DeclineReason): PaymentError

data class InvalidPaymentMethod(val token: String): PaymentError

/** The processor couldn't be reached or failed, so the same payment can be tried again later */
data object PaymentUnavailable: PaymentError

data class AuthorizationNotFound(val authorizationId: String): PaymentError

/** The authorization has already been captured or voided */
data class AuthorizationClosed(val authorizationId: String): PaymentError

data class CaptureNotFound(val captureId: String): PaymentError

/** [refundable] is what's left of the capture after earlier refunds, which [requested] is more than */
data class RefundExceedsCapture(val captureId: String, val refundable: Money, val requested: Money): PaymentError

/** The card's issuer won't take the money back, such as for a closed account, so retrying won't help */
data class RefundRefused(val captureId: String): PaymentError
