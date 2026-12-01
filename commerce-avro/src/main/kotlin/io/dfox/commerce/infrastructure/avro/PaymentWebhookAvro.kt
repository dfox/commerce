package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import com.github.michaelbull.result.zip
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.CaptureNotFound
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentRefunded
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.PaymentVoided
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.paymentwebhooks.AuthorizationClosed as AvroAuthorizationClosed
import io.dfox.commerce.avro.paymentwebhooks.AuthorizationNotFound as AvroAuthorizationNotFound
import io.dfox.commerce.avro.paymentwebhooks.CaptureNotFound as AvroCaptureNotFound
import io.dfox.commerce.avro.paymentwebhooks.DeclineReason as AvroDeclineReason
import io.dfox.commerce.avro.paymentwebhooks.InvalidPaymentMethod as AvroInvalidPaymentMethod
import io.dfox.commerce.avro.paymentwebhooks.PaymentAuthorized as AvroPaymentAuthorized
import io.dfox.commerce.avro.paymentwebhooks.PaymentCaptured as AvroPaymentCaptured
import io.dfox.commerce.avro.paymentwebhooks.PaymentDeclined as AvroPaymentDeclined
import io.dfox.commerce.avro.paymentwebhooks.PaymentFailed as AvroPaymentFailed
import io.dfox.commerce.avro.paymentwebhooks.PaymentRefunded as AvroPaymentRefunded
import io.dfox.commerce.avro.paymentwebhooks.PaymentUnavailable as AvroPaymentUnavailable
import io.dfox.commerce.avro.paymentwebhooks.PaymentVoided as AvroPaymentVoided
import io.dfox.commerce.avro.paymentwebhooks.RefundExceedsCapture as AvroRefundExceedsCapture
import io.dfox.commerce.avro.paymentwebhooks.RefundRefused as AvroRefundRefused

/** The mapping for what the payment processor did, and each call it refused with why */
object PaymentWebhookAvro : AvroMapping<PaymentEvent> {

    override fun toAvro(event: PaymentEvent): SpecificRecord =
        when (event) {
            is PaymentAuthorized -> AvroPaymentAuthorized.newBuilder()
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReference(event.reference)
                .setIdempotencyKey(event.idempotencyKey)
                .setAuthorizationId(event.authorizationId)
                .setAmount(event.amount.toAvro())
                .setMethod(event.method.token)
                .build()
            is PaymentCaptured -> AvroPaymentCaptured.newBuilder()
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReference(event.reference)
                .setIdempotencyKey(event.idempotencyKey)
                .setAuthorizationId(event.authorizationId)
                .setCaptureId(event.captureId)
                .setAmount(event.amount.toAvro())
                .build()
            is PaymentVoided -> AvroPaymentVoided.newBuilder()
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReference(event.reference)
                .setIdempotencyKey(event.idempotencyKey)
                .setAuthorizationId(event.authorizationId)
                .build()
            is PaymentRefunded -> AvroPaymentRefunded.newBuilder()
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReference(event.reference)
                .setIdempotencyKey(event.idempotencyKey)
                .setCaptureId(event.captureId)
                .setRefundId(event.refundId)
                .setAmount(event.amount.toAvro())
                .build()
            is PaymentFailed -> AvroPaymentFailed.newBuilder()
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReference(event.reference)
                .setIdempotencyKey(event.idempotencyKey)
                .setAuthorizationId(event.authorizationId)
                .setError(event.error.toAvro())
                .build()
        }

    override fun fromAvro(record: Any): Result<PaymentEvent, EventDecodeFailed> =
        when (record) {
            is AvroPaymentAuthorized -> record.amount.toMoney().map { amount ->
                PaymentAuthorized(
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    reference = record.reference,
                    idempotencyKey = record.idempotencyKey,
                    authorizationId = record.authorizationId,
                    amount,
                    method = PaymentMethod(record.method)
                )
            }
            is AvroPaymentCaptured -> record.amount.toMoney().map { amount ->
                PaymentCaptured(
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    reference = record.reference,
                    idempotencyKey = record.idempotencyKey,
                    authorizationId = record.authorizationId,
                    captureId = record.captureId,
                    amount
                )
            }
            is AvroPaymentVoided -> Ok(
                PaymentVoided(
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    reference = record.reference,
                    idempotencyKey = record.idempotencyKey,
                    authorizationId = record.authorizationId
                )
            )
            is AvroPaymentRefunded -> record.amount.toMoney().map { amount ->
                PaymentRefunded(
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    reference = record.reference,
                    idempotencyKey = record.idempotencyKey,
                    captureId = record.captureId,
                    refundId = record.refundId,
                    amount
                )
            }
            is AvroPaymentFailed -> record.error.toPaymentError().map { error ->
                PaymentFailed(
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    reference = record.reference,
                    idempotencyKey = record.idempotencyKey,
                    authorizationId = record.authorizationId,
                    error
                )
            }
            else -> unknown(record)
        }

    /**
     * Writes why the processor refused a call.
     *
     * @return the error's own record
     */
    internal fun PaymentError.toAvro(): SpecificRecord =
        when (this) {
            is PaymentDeclined -> AvroPaymentDeclined.newBuilder().setReason(reason.toAvro()).build()
            is InvalidPaymentMethod -> AvroInvalidPaymentMethod.newBuilder().setToken(token).build()
            PaymentUnavailable -> AvroPaymentUnavailable.newBuilder().build()
            is AuthorizationNotFound -> AvroAuthorizationNotFound.newBuilder().setAuthorizationId(authorizationId).build()
            is AuthorizationClosed -> AvroAuthorizationClosed.newBuilder().setAuthorizationId(authorizationId).build()
            is CaptureNotFound -> AvroCaptureNotFound.newBuilder().setCaptureId(captureId).build()
            is RefundExceedsCapture -> AvroRefundExceedsCapture.newBuilder()
                .setCaptureId(captureId)
                .setRefundable(refundable.toAvro())
                .setRequested(requested.toAvro())
                .build()
            is RefundRefused -> AvroRefundRefused.newBuilder().setCaptureId(captureId).build()
        }

    /**
     * Reads why the processor refused a call. The error is a union in the schema, so it's read back as
     * whichever record it holds.
     *
     * @return the error, or an [EventDecodeFailed] if it isn't one or the domain refuses it
     */
    internal fun Any.toPaymentError(): Result<PaymentError, EventDecodeFailed> =
        when (this) {
            is AvroPaymentDeclined -> Ok(PaymentDeclined(reason.toDeclineReason()))
            is AvroInvalidPaymentMethod -> Ok(InvalidPaymentMethod(token))
            is AvroPaymentUnavailable -> Ok(PaymentUnavailable)
            is AvroAuthorizationNotFound -> Ok(AuthorizationNotFound(authorizationId))
            is AvroAuthorizationClosed -> Ok(AuthorizationClosed(authorizationId))
            is AvroCaptureNotFound -> Ok(CaptureNotFound(captureId))
            is AvroRefundExceedsCapture -> zip({ refundable.toMoney() }, { requested.toMoney() }) { refundable, requested ->
                RefundExceedsCapture(captureId, refundable, requested)
            }
            is AvroRefundRefused -> Ok(RefundRefused(captureId))
            else -> unknown(this)
        }

    private fun DeclineReason.toAvro(): AvroDeclineReason =
        when (this) {
            DeclineReason.CARD_DECLINED -> AvroDeclineReason.CARD_DECLINED
            DeclineReason.INSUFFICIENT_FUNDS -> AvroDeclineReason.INSUFFICIENT_FUNDS
            DeclineReason.EXPIRED_CARD -> AvroDeclineReason.EXPIRED_CARD
            DeclineReason.PROCESSING_ERROR -> AvroDeclineReason.PROCESSING_ERROR
        }

    private fun AvroDeclineReason.toDeclineReason(): DeclineReason =
        when (this) {
            AvroDeclineReason.CARD_DECLINED -> DeclineReason.CARD_DECLINED
            AvroDeclineReason.INSUFFICIENT_FUNDS -> DeclineReason.INSUFFICIENT_FUNDS
            AvroDeclineReason.EXPIRED_CARD -> DeclineReason.EXPIRED_CARD
            AvroDeclineReason.PROCESSING_ERROR -> DeclineReason.PROCESSING_ERROR
        }
}
