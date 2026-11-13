package io.dfox.commerce.domain.payments

import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.Money
import kotlin.time.Instant

/**
 * What the processor did, as a vendor's event feed or webhooks report it. [sequenceNumber] counts
 * in order the events about the same thing, which is the payment for an authorization, the
 * authorization for a capture or void, and the capture for a refund. [reference] is the caller's
 * name for the payment. Each call
 * the processor answers sends exactly one, naming the call's [idempotencyKey], as Stripe's events
 * name the request that caused them, so the events are a complete record of what it answered.
 */
sealed interface PaymentEvent : DomainEvent {
    val sequenceNumber: Int
    val createdAt: Instant
    val reference: String?
    val idempotencyKey: String
}

/** [method] is the card it was held on, which decides what can happen to the payment later */
data class PaymentAuthorized(
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val reference: String,
    override val idempotencyKey: String,
    val authorizationId: String,
    val amount: Money,
    val method: PaymentMethod
): PaymentEvent

data class PaymentCaptured(
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val reference: String,
    override val idempotencyKey: String,
    val authorizationId: String,
    val captureId: String,
    val amount: Money
): PaymentEvent

data class PaymentVoided(
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val reference: String,
    override val idempotencyKey: String,
    val authorizationId: String
): PaymentEvent

/** [amount] went back to the card out of what [captureId] took. [reference] names the refund. */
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
 * A call that the processor refused or couldn't complete. Its [reference] and [authorizationId]
 * are only known if the call named an authorization that exists, or was an authorization.
 */
data class PaymentFailed(
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val reference: String?,
    override val idempotencyKey: String,
    val authorizationId: String?,
    val error: PaymentError
): PaymentEvent
