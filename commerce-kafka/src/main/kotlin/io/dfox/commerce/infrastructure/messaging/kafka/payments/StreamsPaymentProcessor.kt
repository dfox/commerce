package io.dfox.commerce.infrastructure.messaging.kafka.payments

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.Authorization
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.payments.PaymentVoided
import io.dfox.commerce.domain.payments.Refund
import io.dfox.commerce.infrastructure.avro.ProcessorAnswer
import io.dfox.commerce.infrastructure.avro.ProcessorCall
import io.dfox.commerce.infrastructure.messaging.kafka.payments.PaymentCallsTopology
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules

/**
 * The fake payment processor on Kafka Streams, which stands in for a card processor, answering each
 * call as [FakeProcessorRules][io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules]
 * says. Each call is answered by the task that owns its payment's partition, and its webhook is its
 * record. Reads come from this node's copy.
 *
 * @param aggregates the aggregates' topology, which runs the processor's calls and holds this
 * node's copy of its records
 */
class StreamsPaymentProcessor(private val aggregates: StreamsAggregates) : PaymentProcessor {

    /** What has happened to an authorization, as a vendor's dashboard would show it */
    enum class Status {
        /** The amount is held */
        AUTHORIZED,
        /** The amount was taken */
        CAPTURED,
        /** The amount was let go of */
        VOIDED
    }

    /** Sends the call to the task that owns the reference's partition, and waits for its answer */
    override suspend fun authorize(
        amount: Money,
        method: PaymentMethod,
        reference: String,
        idempotencyKey: String
    ): Result<Authorization, PaymentError> =
        when (val answer = aggregates.call(ProcessorCall.Authorize(amount, method, reference, idempotencyKey))) {
            is ProcessorAnswer.Authorized -> Ok(answer.authorization)
            is ProcessorAnswer.Refused -> Err(answer.error)
            else -> throw IllegalStateException("Authorizing was answered with $answer")
        }

    /** Sends the call to the task that owns the authorization's partition, and waits for its answer */
    override suspend fun capture(authorizationId: String, idempotencyKey: String): Result<Capture, PaymentError> =
        when (val answer = aggregates.call(ProcessorCall.Capture(authorizationId, idempotencyKey))) {
            is ProcessorAnswer.Captured -> Ok(answer.capture)
            is ProcessorAnswer.Refused -> Err(answer.error)
            else -> throw IllegalStateException("Capturing was answered with $answer")
        }

    /** Sends the call to the task that owns the authorization's partition, and waits for its answer */
    override suspend fun void(authorizationId: String, idempotencyKey: String): Result<Unit, PaymentError> =
        when (val answer = aggregates.call(ProcessorCall.Void(authorizationId, idempotencyKey))) {
            ProcessorAnswer.Done -> Ok(Unit)
            is ProcessorAnswer.Refused -> Err(answer.error)
            else -> throw IllegalStateException("Voiding was answered with $answer")
        }

    /** Sends the call to the task that owns the capture's partition, and waits for its answer */
    override suspend fun refund(
        captureId: String,
        amount: Money,
        reference: String,
        idempotencyKey: String
    ): Result<Refund, PaymentError> =
        when (val answer = aggregates.call(ProcessorCall.Refund(captureId, amount, reference, idempotencyKey))) {
            is ProcessorAnswer.Refunded -> Ok(answer.refund)
            is ProcessorAnswer.Refused -> Err(answer.error)
            else -> throw IllegalStateException("Refunding was answered with $answer")
        }

    /** Reads the payment's capture from this node's copy */
    override suspend fun findCapture(reference: String): Result<Capture?, PaymentError> =
        Ok(
            (aggregates.findWebhook(PaymentCallsTopology.captureFor(reference)) as PaymentCaptured?)?.let(
                FakeProcessorRules.Companion::captureOf
            )
        )

    /**
     * Reads the authorizations still held from this node's copy, in one read, since only a few are
     * ever held for one payment.
     */
    override suspend fun findAuthorizations(reference: String): Result<List<Authorization>, PaymentError> {
        val (from, to) = PaymentCallsTopology.heldFor(reference)
        return Ok(
            aggregates.findWebhooks(from, to)
                .filterIsInstance<PaymentAuthorized>()
                .map { authorized ->
                    Authorization(
                        authorized.authorizationId,
                        authorized.amount,
                        authorized.reference
                    )
                }
        )
    }

    /**
     * Finds what has happened to an authorization, as a vendor's dashboard would show it.
     *
     * @param authorizationId the authorization's ID
     * @return its status, or null if there's no such authorization
     */
    fun findStatus(authorizationId: String): Status? =
        when (aggregates.findWebhook(PaymentCallsTopology.closingOf(authorizationId))) {
            is PaymentCaptured -> Status.CAPTURED
            is PaymentVoided -> Status.VOIDED
            else -> aggregates.findWebhook(PaymentCallsTopology.authorizationOf(authorizationId))?.let { Status.AUTHORIZED }
        }
}