package io.dfox.commerce.domain.payments

import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.Money
import kotlin.time.Instant

/**
 * What the payment processor did, as a vendor's webhooks report it. Each call the processor answers
 * sends exactly one, naming the call's [idempotencyKey], as Stripe's events name the request that
 * caused them, so the events are a complete record of what it answered.
 */
sealed interface PaymentEvent : DomainEvent {
    /**
     * Where it comes among the events about the same thing, which is the payment for an
     * authorization, the authorization for a capture or void, and the capture for a refund
     */
    val sequenceNumber: Int

    /** When it happened */
    val createdAt: Instant

    /** The caller's name for the payment, such as a checkout's ID, or null if it isn't known */
    val reference: String?

    /** The key of the call it answers */
    val idempotencyKey: String
}

/**
 * Money is held on the shopper's card.
 *
 * @property authorizationId the processor's ID for the hold
 * @property amount how much
 * @property method the card it was held on, which decides what can happen to the payment later
 */
data class PaymentAuthorized(
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val reference: String,
    override val idempotencyKey: String,
    val authorizationId: String,
    val amount: Money,
    val method: PaymentMethod
): PaymentEvent

/**
 * Money held on the card was taken.
 *
 * @property authorizationId the hold it was taken from
 * @property captureId the processor's ID for what was taken
 * @property amount how much
 */
data class PaymentCaptured(
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val reference: String,
    override val idempotencyKey: String,
    val authorizationId: String,
    val captureId: String,
    val amount: Money
): PaymentEvent

/**
 * Money held on the card was let go, without being taken.
 *
 * @property authorizationId the hold that was let go
 */
data class PaymentVoided(
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val reference: String,
    override val idempotencyKey: String,
    val authorizationId: String
): PaymentEvent

/**
 * Money went back to the card, out of what a capture took. Its [reference] names the refund.
 *
 * @property captureId the capture it came out of
 * @property refundId the processor's ID for the refund
 * @property amount how much
 */
data class PaymentRefunded(
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val reference: String,
    override val idempotencyKey: String,
    val captureId: String,
    val refundId: String,
    val amount: Money
): PaymentEvent

/**
 * The processor refused a call, or couldn't complete it. Its [reference] and [authorizationId] are
 * only known if the call named an authorization that exists, or was an authorization.
 *
 * @property authorizationId the authorization the call was about, or null if it isn't known
 * @property error why
 */
data class PaymentFailed(
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val reference: String?,
    override val idempotencyKey: String,
    val authorizationId: String?,
    val error: PaymentError
): PaymentEvent
