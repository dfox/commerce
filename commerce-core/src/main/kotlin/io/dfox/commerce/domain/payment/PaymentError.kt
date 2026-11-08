package io.dfox.commerce.domain.payment

import io.dfox.commerce.domain.DomainError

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
