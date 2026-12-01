package io.dfox.commerce.infrastructure.avro

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.PaymentMethod

/**
 * A call that changes the payment processor's records, as one node sends it to the node that owns
 * what it's about. Each carries the idempotency key its caller gave, so a call sent twice is made
 * once.
 */
sealed interface ProcessorCall {
    /**
     * Holds an amount on a card.
     *
     * @property amount how much to hold
     * @property method the card
     * @property reference the caller's name for the payment, such as a checkout's ID
     * @property idempotencyKey the caller's key for the call
     */
    data class Authorize(val amount: Money, val method: PaymentMethod, val reference: String, val idempotencyKey: String) : ProcessorCall

    /**
     * Takes the amount an authorization holds.
     *
     * @property authorizationId the authorization
     * @property idempotencyKey the caller's key for the call
     */
    data class Capture(val authorizationId: String, val idempotencyKey: String) : ProcessorCall

    /**
     * Lets go of the amount an authorization holds.
     *
     * @property authorizationId the authorization
     * @property idempotencyKey the caller's key for the call
     */
    data class Void(val authorizationId: String, val idempotencyKey: String) : ProcessorCall

    /**
     * Gives back some or all of what a capture took.
     *
     * @property captureId the capture
     * @property amount how much to give back
     * @property reference the caller's name for the refund, such as a return's ID
     * @property idempotencyKey the caller's key for the call
     */
    data class Refund(val captureId: String, val amount: Money, val reference: String, val idempotencyKey: String) : ProcessorCall
}
