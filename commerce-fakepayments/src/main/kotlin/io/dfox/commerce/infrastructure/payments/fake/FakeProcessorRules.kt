package io.dfox.commerce.infrastructure.payments.fake

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.Authorization
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.CaptureNotFound
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentRefunded
import io.dfox.commerce.domain.payments.PaymentVoided
import io.dfox.commerce.domain.payments.Refund
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.infrastructure.avro.ProcessorAnswer
import io.dfox.commerce.infrastructure.avro.ProcessorCall
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * How the fake processor answers each call. Like a vendor's test mode, it decides each payment
 * from the token, which is named after one of Stripe's test payment methods, and moves no real
 * money. Each call it answers sends exactly one webhook, which is how its records are kept, and a
 * call repeated with the same idempotency key is answered with the webhook the first one sent.
 *
 * [idWith] makes an ID from [random][idWith]'s that goes to the same partition as a key, so a
 * payment's webhooks are all in one partition: an authorization's ID goes with its reference, and
 * a capture's with its authorization.
 */
class FakeProcessorRules(private val idWith: (key: String, random: () -> String) -> String) {

    /** A webhook that answers a call, and whether it's new, and so is to be sent, or answered an earlier call */
    data class Webhook(val event: PaymentEvent, val isNew: Boolean)

    /** The webhook that answers [call], made at [at] if it's new, from what [records] holds */
    suspend fun webhookFor(call: ProcessorCall, records: PaymentRecords, at: Instant): Webhook {
        val answered = records.findAnswer(idempotencyKeyOf(call))
        if (answered != null) {
            return Webhook(answered, isNew = false)
        }
        val sequenceNumber = (records.findLatest(keyOf(call))?.sequenceNumber ?: 0) + 1
        val event = when (call) {
            is ProcessorCall.Authorize -> authorize(call, sequenceNumber, at)
            is ProcessorCall.Capture -> closing(records, sequenceNumber, call.authorizationId, call.idempotencyKey, at) { authorized ->
                PaymentCaptured(
                    sequenceNumber,
                    createdAt = at,
                    reference = authorized.reference,
                    call.idempotencyKey,
                    call.authorizationId,
                    captureId = idWith(call.authorizationId) { "cap_${Uuid.random()}" },
                    amount = authorized.amount
                )
            }
            is ProcessorCall.Void -> closing(records, sequenceNumber, call.authorizationId, call.idempotencyKey, at) { authorized ->
                PaymentVoided(
                    sequenceNumber,
                    createdAt = at,
                    reference = authorized.reference,
                    call.idempotencyKey,
                    call.authorizationId
                )
            }
            is ProcessorCall.Refund -> refund(records, call, sequenceNumber, at)
        }
        return Webhook(event, isNew = true)
    }

    private fun authorize(call: ProcessorCall.Authorize, sequenceNumber: Int, at: Instant): PaymentEvent {
        val decline = DECLINES[call.method.token]
        return when {
            call.method.token == SUCCEEDS || call.method.token == REFUND_FAILS ->
                PaymentAuthorized(
                    sequenceNumber,
                    createdAt = at,
                    call.reference,
                    call.idempotencyKey,
                    authorizationId = idWith(call.reference) { "auth_${Uuid.random()}" },
                    call.amount,
                    call.method
                )
            decline != null -> failed(sequenceNumber, call.reference, null, call.idempotencyKey, PaymentDeclined(decline), at)
            else -> failed(sequenceNumber, call.reference, null, call.idempotencyKey, InvalidPaymentMethod(call.method.token), at)
        }
    }

    /** Only a held authorization can be captured or voided, and only once, which [close] decides */
    private suspend fun closing(
        records: PaymentRecords,
        sequenceNumber: Int,
        authorizationId: String,
        idempotencyKey: String,
        at: Instant,
        close: (PaymentAuthorized) -> PaymentEvent
    ): PaymentEvent {
        val authorized = records.findAuthorization(authorizationId)
        return when {
            authorized == null ->
                failed(sequenceNumber, null, authorizationId, idempotencyKey, AuthorizationNotFound(authorizationId), at)
            records.findClosing(authorizationId) != null ->
                failed(sequenceNumber, authorized.reference, authorizationId, idempotencyKey, AuthorizationClosed(authorizationId), at)
            else -> close(authorized)
        }
    }

    /**
     * Refunds a capture, unless it was paid for with [REFUND_FAILS], whose issuer refuses every
     * refund, as Stripe's test card does
     */
    private suspend fun refund(records: PaymentRecords, call: ProcessorCall.Refund, sequenceNumber: Int, at: Instant): PaymentEvent {
        val captured = records.findCapture(call.captureId)
        val method = captured?.let { records.findAuthorization(it.authorizationId)?.method }
        val refundable = captured?.let { it.amount - (records.findRefunded(call.captureId) ?: Money.zero(it.amount.currency)) }
        return when {
            captured == null || method == null || refundable == null ->
                failed(sequenceNumber, call.reference, null, call.idempotencyKey, CaptureNotFound(call.captureId), at)
            method.token == REFUND_FAILS -> failed(sequenceNumber, call.reference, null, call.idempotencyKey, RefundRefused(call.captureId), at)
            call.amount.amount > refundable.amount ->
                failed(sequenceNumber, call.reference, null, call.idempotencyKey, RefundExceedsCapture(call.captureId, refundable, call.amount), at)
            else ->
                PaymentRefunded(
                    sequenceNumber,
                    createdAt = at,
                    call.reference,
                    call.idempotencyKey,
                    call.captureId,
                    refundId = "re_${Uuid.random()}",
                    call.amount
                )
        }
    }

    private fun failed(
        sequenceNumber: Int,
        reference: String?,
        authorizationId: String?,
        idempotencyKey: String,
        error: PaymentError,
        at: Instant
    ) =
        PaymentFailed(
            sequenceNumber,
            createdAt = at,
            reference,
            idempotencyKey,
            authorizationId,
            error
        )

    companion object {
        const val SUCCEEDS = "pm_card_visa"

        /** Pays like [SUCCEEDS], but every refund of the payment is refused */
        const val REFUND_FAILS = "pm_card_refundFail"

        private val DECLINES = mapOf(
            "pm_card_chargeDeclined" to DeclineReason.CARD_DECLINED,
            "pm_card_chargeDeclinedInsufficientFunds" to DeclineReason.INSUFFICIENT_FUNDS,
            "pm_card_chargeDeclinedExpiredCard" to DeclineReason.EXPIRED_CARD,
            "pm_card_chargeDeclinedProcessingError" to DeclineReason.PROCESSING_ERROR
        )

        /**
         * What [call] is about, which is the key of the webhook it sends, so calls about the same
         * thing take turns: authorizing is about the payment's reference, capturing or voiding
         * about the authorization, and refunding about the capture
         */
        fun keyOf(call: ProcessorCall): String =
            when (call) {
                is ProcessorCall.Authorize -> call.reference
                is ProcessorCall.Capture -> call.authorizationId
                is ProcessorCall.Void -> call.authorizationId
                is ProcessorCall.Refund -> call.captureId
            }

        /** The key that makes a repeat of [call] answered by its first webhook */
        fun idempotencyKeyOf(call: ProcessorCall): String =
            when (call) {
                is ProcessorCall.Authorize -> call.idempotencyKey
                is ProcessorCall.Capture -> call.idempotencyKey
                is ProcessorCall.Void -> call.idempotencyKey
                is ProcessorCall.Refund -> call.idempotencyKey
            }

        /** The answer that [webhook] recorded, as the call that sent it returned it */
        fun answerOf(webhook: PaymentEvent): ProcessorAnswer =
            when (webhook) {
                is PaymentAuthorized -> ProcessorAnswer.Authorized(Authorization(webhook.authorizationId, webhook.amount, webhook.reference))
                is PaymentCaptured -> ProcessorAnswer.Captured(captureOf(webhook))
                is PaymentVoided -> ProcessorAnswer.Done
                is PaymentRefunded -> ProcessorAnswer.Refunded(Refund(webhook.refundId, webhook.captureId, webhook.amount))
                is PaymentFailed -> ProcessorAnswer.Refused(webhook.error)
            }

        fun captureOf(webhook: PaymentCaptured) = Capture(webhook.captureId, webhook.authorizationId, webhook.amount)
    }
}
