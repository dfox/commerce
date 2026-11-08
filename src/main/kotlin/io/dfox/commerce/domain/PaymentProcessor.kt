package io.dfox.commerce.domain

import com.github.michaelbull.result.Result
import kotlinx.coroutines.flow.SharedFlow
import kotlin.time.Instant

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

/** Why the card's issuer refused a payment, which the shopper can act on by using another card */
enum class DeclineReason {
    CARD_DECLINED,
    INSUFFICIENT_FUNDS,
    EXPIRED_CARD,
    PROCESSING_ERROR
}

sealed interface PaymentError

data class PaymentDeclined(val reason: DeclineReason): PaymentError

data class InvalidPaymentMethod(val token: String): PaymentError

/** The processor couldn't be reached or failed, so the same payment can be tried again later */
data object PaymentUnavailable: PaymentError

data class AuthorizationNotFound(val authorizationId: String): PaymentError

/** The authorization has already been captured or voided */
data class AuthorizationClosed(val authorizationId: String): PaymentError

/**
 * What the processor did, as a vendor's event feed or webhooks report it. [sequenceNumber] counts
 * the processor's events in order, and [reference] is the caller's name for the payment.
 */
sealed interface PaymentEvent : Event {
    val sequenceNumber: Int
    val createdAt: Instant
    val reference: String?
}

data class PaymentAuthorized(
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val reference: String,
    val authorizationId: String,
    val amount: Money
): PaymentEvent

data class PaymentCaptured(
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val reference: String,
    val authorizationId: String,
    val captureId: String,
    val amount: Money
): PaymentEvent

data class PaymentVoided(
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val reference: String,
    val authorizationId: String
): PaymentEvent

/**
 * A call that the processor refused or couldn't complete. Its [reference] and [authorizationId]
 * are only known if the call named an authorization that exists, or was an authorization.
 */
data class PaymentFailed(
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val reference: String?,
    val authorizationId: String?,
    val error: PaymentError
): PaymentEvent

/**
 * Takes card payments, modelled on vendors' APIs such as Stripe's manual capture, Adyen's
 * authorise and capture, and Braintree's authorize and settle. Authorizing holds money on the card,
 * and capturing takes it, so a sale can be checked before any money moves. Voiding releases the
 * hold. Every call takes an idempotency key, and repeating a call with the same key returns the
 * first result rather than doing it again, so a call that timed out can be retried safely. A
 * repeated call publishes nothing, because nothing happened again.
 */
interface PaymentProcessor {
    /** What it did, starting with some recent events for each new subscriber */
    val events: SharedFlow<PaymentEvent>

    /** Each call that it refused or couldn't complete, as well as being returned to the caller */
    val errors: SharedFlow<PaymentFailed>

    suspend fun authorize(
        amount: Money,
        method: PaymentMethod,
        reference: String,
        idempotencyKey: String
    ): Result<Authorization, PaymentError>

    suspend fun capture(authorizationId: String, idempotencyKey: String): Result<Capture, PaymentError>

    suspend fun void(authorizationId: String, idempotencyKey: String): Result<Unit, PaymentError>
}
