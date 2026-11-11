package io.dfox.commerce.domain.payments

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Money

/**
 * How the shopper pays, as a token that stands for card details only the processor sees. A
 * vendor's client library makes one in the browser, so a card number never reaches the server.
 */
data class PaymentMethod(val token: String)

/**
 * Money held on the shopper's card, until it's captured or voided. [reference] is the caller's
 * own name for the payment, such as a checkout's ID, as vendors let a payment carry.
 */
data class Authorization(val id: String, val amount: Money, val reference: String)

/** Money taken from the shopper's card, under the authorization that held it */
data class Capture(val id: String, val authorizationId: String, val amount: Money)

/** Money given back to the card, out of what [captureId] took */
data class Refund(val id: String, val captureId: String, val amount: Money)

/**
 * Takes card payments, modelled on vendors' APIs such as Stripe's manual capture, Adyen's
 * authorise and capture, and Braintree's authorize and settle. Authorizing holds money on the card,
 * and capturing takes it, so a sale can be checked before any money moves. Voiding releases the
 * hold, and refunding gives back some or all of what was captured. Every call takes an idempotency key, and repeating a call with the same key returns the
 * first result rather than doing it again, so a call that timed out can be retried safely. Like a
 * vendor, it sends what it did, and each call it refused, as webhooks, as [PaymentEvent]s. A
 * repeated call sends nothing, because nothing happened again.
 */
interface PaymentProcessor {
    suspend fun authorize(
        amount: Money,
        method: PaymentMethod,
        reference: String,
        idempotencyKey: String
    ): Result<Authorization, PaymentError>

    suspend fun capture(authorizationId: String, idempotencyKey: String): Result<Capture, PaymentError>

    suspend fun void(authorizationId: String, idempotencyKey: String): Result<Unit, PaymentError>

    /**
     * The money taken for the payment the caller named [reference], or null if none was taken, as
     * a vendor lets a caller search its payments by their own reference
     */
    suspend fun findCapture(reference: String): Result<Capture?, PaymentError>

    /**
     * The authorizations for the payment the caller named [reference] that still hold money,
     * neither captured nor voided, such as one whose answer was lost. Empty if there are none.
     */
    suspend fun findAuthorizations(reference: String): Result<List<Authorization>, PaymentError>

    /** Gives back [amount] of what [captureId] took. [reference] is the caller's name for the refund. */
    suspend fun refund(
        captureId: String,
        amount: Money,
        reference: String,
        idempotencyKey: String
    ): Result<Refund, PaymentError>
}
