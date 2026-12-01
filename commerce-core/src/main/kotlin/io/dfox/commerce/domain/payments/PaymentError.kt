package io.dfox.commerce.domain.payments

import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.Money

/** Why the card's issuer refused a payment, which the shopper can act on by using another card */
enum class DeclineReason {
    /** The issuer declined it without saying why */
    CARD_DECLINED,

    /** The card hasn't enough money on it */
    INSUFFICIENT_FUNDS,

    /** The card has expired */
    EXPIRED_CARD,

    /** The issuer had a problem handling it, so the same card may work later */
    PROCESSING_ERROR
}

/** Why the payment processor refused a call, or couldn't complete it */
sealed interface PaymentError : DomainError

/**
 * The card's issuer refused the payment.
 *
 * @property reason why
 */
data class PaymentDeclined(val reason: DeclineReason): PaymentError

/**
 * The processor doesn't know the payment method.
 *
 * @property token the method's token
 */
data class InvalidPaymentMethod(val token: String): PaymentError

/** The processor couldn't be reached or failed, so the same payment can be tried again later */
data object PaymentUnavailable: PaymentError

/**
 * The processor has no such authorization.
 *
 * @property authorizationId the authorization's ID
 */
data class AuthorizationNotFound(val authorizationId: String): PaymentError

/**
 * The authorization has already been captured or voided.
 *
 * @property authorizationId the authorization's ID
 */
data class AuthorizationClosed(val authorizationId: String): PaymentError

/**
 * The processor has no such capture.
 *
 * @property captureId the capture's ID
 */
data class CaptureNotFound(val captureId: String): PaymentError

/**
 * A refund asked for more than is left of the capture.
 *
 * @property captureId the capture's ID
 * @property refundable what's left of the capture after earlier refunds
 * @property requested what was asked for, which is more than [refundable]
 */
data class RefundExceedsCapture(val captureId: String, val refundable: Money, val requested: Money): PaymentError

/**
 * The card's issuer won't take the money back, such as for a closed account, so retrying won't
 * help.
 *
 * @property captureId the capture's ID
 */
data class RefundRefused(val captureId: String): PaymentError
