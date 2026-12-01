package io.dfox.commerce.domain.payments

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Money

/**
 * How the shopper pays, as a token that stands for card details only the processor sees. A
 * vendor's client library makes one in the browser, so a card number never reaches the server.
 *
 * @property token the token
 */
data class PaymentMethod(val token: String)

/**
 * Money held on the shopper's card, until it's captured or voided.
 *
 * @property id the processor's ID for it
 * @property amount how much
 * @property reference the caller's own name for the payment, such as a checkout's ID, as vendors
 * let a payment carry
 */
data class Authorization(val id: String, val amount: Money, val reference: String)

/**
 * Money taken from the shopper's card, under the authorization that held it.
 *
 * @property id the processor's ID for it
 * @property authorizationId the authorization that held it
 * @property amount how much
 */
data class Capture(val id: String, val authorizationId: String, val amount: Money)

/**
 * Money given back to the card, out of what a capture took.
 *
 * @property id the processor's ID for it
 * @property captureId the capture it came out of
 * @property amount how much
 */
data class Refund(val id: String, val captureId: String, val amount: Money)

/**
 * Takes card payments, modelled on vendors' APIs such as Stripe's manual capture, Adyen's authorise
 * and capture, and Braintree's authorize and settle. Authorizing holds money on the card, and
 * capturing takes it, so a sale can be checked before any money moves. Voiding releases the hold,
 * and refunding gives back some or all of what was captured. Every call takes an idempotency key,
 * and repeating a call with the same key returns the first result rather than doing it again, so a
 * call that timed out can be retried safely. Like a vendor, it sends what it did, and each call it
 * refused, as webhooks, as [PaymentEvent]s. A repeated call sends nothing, because nothing happened
 * again.
 */
interface PaymentProcessor {
    /**
     * Holds money on the shopper's card.
     *
     * @param amount how much
     * @param method the card
     * @param reference the caller's name for the payment, such as a checkout's ID
     * @param idempotencyKey the call's key, so that repeating it returns the first result
     * @return the [Authorization], or a [PaymentError] saying why it can't be held, such as
     * [PaymentDeclined] or [PaymentUnavailable]
     */
    suspend fun authorize(
        amount: Money,
        method: PaymentMethod,
        reference: String,
        idempotencyKey: String
    ): Result<Authorization, PaymentError>

    /**
     * Takes the money an authorization holds.
     *
     * @param authorizationId the authorization
     * @param idempotencyKey the call's key, so that repeating it returns the first result
     * @return the [Capture], or a [PaymentError] saying why it can't be taken
     */
    suspend fun capture(authorizationId: String, idempotencyKey: String): Result<Capture, PaymentError>

    /**
     * Lets go of the money an authorization holds, without taking it.
     *
     * @param authorizationId the authorization
     * @param idempotencyKey the call's key, so that repeating it returns the first result
     * @return nothing if it's let go, or a [PaymentError] saying why it can't be
     */
    suspend fun void(authorizationId: String, idempotencyKey: String): Result<Unit, PaymentError>

    /**
     * Finds the money taken for a payment, as a vendor lets a caller search its payments by their
     * own reference.
     *
     * @param reference the caller's name for the payment
     * @return the [Capture], or null if none was taken, or [PaymentUnavailable]
     */
    suspend fun findCapture(reference: String): Result<Capture?, PaymentError>

    /**
     * Finds the authorizations for a payment that still hold money, neither captured nor voided,
     * such as one whose answer was lost.
     *
     * @param reference the caller's name for the payment
     * @return the authorizations, or an empty list if there are none, or [PaymentUnavailable]
     */
    suspend fun findAuthorizations(reference: String): Result<List<Authorization>, PaymentError>

    /**
     * Gives back some or all of what a capture took.
     *
     * @param captureId the capture
     * @param amount how much to give back
     * @param reference the caller's name for the refund, such as a return's ID
     * @param idempotencyKey the call's key, so that repeating it returns the first result
     * @return the [Refund], or a [PaymentError] saying why it can't be given, such as
     * [RefundRefused] or [RefundExceedsCapture]
     */
    suspend fun refund(
        captureId: String,
        amount: Money,
        reference: String,
        idempotencyKey: String
    ): Result<Refund, PaymentError>
}
