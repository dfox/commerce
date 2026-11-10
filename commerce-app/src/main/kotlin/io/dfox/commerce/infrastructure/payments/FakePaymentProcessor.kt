package io.dfox.commerce.infrastructure.payments

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.payments.Authorization
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.CaptureNotFound
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.payments.PaymentRefunded
import io.dfox.commerce.domain.payments.Refund
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.domain.payments.PaymentVoided
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryLogTransactions
import io.dfox.commerce.infrastructure.messaging.TopicRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.service.now
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Stands in for a card processor. Like a vendor's test mode, it decides each payment from the
 * token, which is named after one of Stripe's test payment methods, and moves no real money.
 *
 * It keeps its records as the webhooks it sends: each call it answers sends exactly one, to
 * [webhooks], and its authorizations, captures, refunds and answers are built from them, so they
 * survive a restart as a vendor's would. Sending a webhook is what saves the call. One lock covers
 * the whole account, as a single key of its records, so its calls take turns.
 */
class FakePaymentProcessor(
    webhooks: AggregateLog<PaymentEvent> =
        AggregateLog(InMemoryEventLog(TopicSpecs.paymentWebhooks), InMemoryLogTransactions),
    private val clock: () -> Instant = ::now
) : TopicRepository<String, PaymentEvent>(webhooks, { ACCOUNT }), PaymentProcessor {

    enum class Status {
        AUTHORIZED,
        CAPTURED,
        VOIDED
    }

    private class Held(val authorization: Authorization, val status: Status, val method: PaymentMethod)

    private class Captured(val capture: Capture, val method: PaymentMethod)

    private val held = ConcurrentHashMap<String, Held>()

    private val captures = ConcurrentHashMap<String, Captured>()

    private val capturesByReference = ConcurrentHashMap<String, Capture>()

    // How much of each capture has gone back. A refund has a reference of its own, so its webhook
    // can be read before its capture's when the records are built, and is kept apart from it.
    private val refunded = ConcurrentHashMap<String, Money>()

    /** Each call's answer by its idempotency key, so that repeating a call answers it again */
    private val answers = ConcurrentHashMap<String, Result<Any, PaymentError>>()

    @Volatile
    private var sequenceNumber = 0

    override suspend fun authorize(
        amount: Money,
        method: PaymentMethod,
        reference: String,
        idempotencyKey: String
    ): Result<Authorization, PaymentError> =
        once(idempotencyKey) {
            val decline = DECLINES[method.token]
            when {
                method.token == SUCCEEDS || method.token == REFUND_FAILS ->
                    PaymentAuthorized(
                        sequenceNumber = next(),
                        createdAt = clock(),
                        reference,
                        idempotencyKey,
                        authorizationId = "auth_${Uuid.random()}",
                        amount,
                        method
                    )
                decline != null -> failed(reference, null, idempotencyKey, PaymentDeclined(decline))
                else -> failed(reference, null, idempotencyKey, InvalidPaymentMethod(method.token))
            }
        }

    override suspend fun capture(authorizationId: String, idempotencyKey: String): Result<Capture, PaymentError> =
        once(idempotencyKey) {
            closing(authorizationId, idempotencyKey) { current ->
                PaymentCaptured(
                    sequenceNumber = next(),
                    createdAt = clock(),
                    reference = current.authorization.reference,
                    idempotencyKey,
                    authorizationId,
                    captureId = "cap_${Uuid.random()}",
                    amount = current.authorization.amount
                )
            }
        }

    override suspend fun void(authorizationId: String, idempotencyKey: String): Result<Unit, PaymentError> =
        once(idempotencyKey) {
            closing(authorizationId, idempotencyKey) { current ->
                PaymentVoided(
                    sequenceNumber = next(),
                    createdAt = clock(),
                    reference = current.authorization.reference,
                    idempotencyKey,
                    authorizationId
                )
            }
        }

    /**
     * Refunds a capture, unless it was paid for with [REFUND_FAILS], whose issuer refuses every
     * refund, as Stripe's test card does
     */
    override suspend fun refund(
        captureId: String,
        amount: Money,
        reference: String,
        idempotencyKey: String
    ): Result<Refund, PaymentError> =
        once(idempotencyKey) {
            val captured = captures[captureId]
            val refundable = captured?.let { it.capture.amount - (refunded[captureId] ?: Money.zero(it.capture.amount.currency)) }
            when {
                captured == null || refundable == null -> failed(reference, null, idempotencyKey, CaptureNotFound(captureId))
                captured.method.token == REFUND_FAILS -> failed(reference, null, idempotencyKey, RefundRefused(captureId))
                amount.amount > refundable.amount ->
                    failed(reference, null, idempotencyKey, RefundExceedsCapture(captureId, refundable, amount))
                else ->
                    PaymentRefunded(
                        sequenceNumber = next(),
                        createdAt = clock(),
                        reference,
                        idempotencyKey,
                        captureId,
                        refundId = "re_${Uuid.random()}",
                        amount
                    )
            }
        }

    override suspend fun findCapture(reference: String): Result<Capture?, PaymentError> =
        read(ACCOUNT) { Ok(capturesByReference[reference]) }

    /** What has happened to the authorization, as a vendor's dashboard would show it */
    suspend fun findStatus(authorizationId: String): Status? = read(ACCOUNT) { held[authorizationId]?.status }

    /** Only a held authorization can be captured or voided, and only once, which [close] decides */
    private fun closing(
        authorizationId: String,
        idempotencyKey: String,
        close: (Held) -> PaymentEvent
    ): PaymentEvent {
        val current = held[authorizationId]
        return when {
            current == null -> failed(null, authorizationId, idempotencyKey, AuthorizationNotFound(authorizationId))
            current.status != Status.AUTHORIZED ->
                failed(current.authorization.reference, authorizationId, idempotencyKey, AuthorizationClosed(authorizationId))
            else -> close(current)
        }
    }

    private fun failed(reference: String?, authorizationId: String?, idempotencyKey: String, error: PaymentError) =
        PaymentFailed(
            sequenceNumber = next(),
            createdAt = clock(),
            reference,
            idempotencyKey,
            authorizationId,
            error
        )

    private fun next(): Int = sequenceNumber + 1

    /**
     * Answers the first call with [idempotencyKey] by deciding its webhook with [decide] and
     * sending it, and every later call with the same answer, which the webhook recorded
     */
    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> once(idempotencyKey: String, decide: () -> PaymentEvent): Result<T, PaymentError> =
        withLock(ACCOUNT) {
            answers[idempotencyKey] ?: run {
                record(decide())
                answers.getValue(idempotencyKey)
            }
        } as Result<T, PaymentError>

    override fun apply(event: PaymentEvent) {
        sequenceNumber = maxOf(sequenceNumber, event.sequenceNumber)
        answers[event.idempotencyKey] = when (event) {
            is PaymentAuthorized -> {
                val authorization = Authorization(event.authorizationId, event.amount, event.reference)
                held[authorization.id] = Held(authorization, Status.AUTHORIZED, event.method)
                Ok(authorization)
            }
            is PaymentCaptured -> {
                val capture = Capture(event.captureId, event.authorizationId, event.amount)
                captures[capture.id] = Captured(capture, close(event.authorizationId, Status.CAPTURED).method)
                capturesByReference[event.reference] = capture
                Ok(capture)
            }
            is PaymentVoided -> {
                val _ = close(event.authorizationId, Status.VOIDED)
                Ok(Unit)
            }
            is PaymentRefunded -> {
                val _ = refunded.merge(event.captureId, event.amount, Money::plus)
                Ok(Refund(event.refundId, event.captureId, event.amount))
            }
            is PaymentFailed -> Err(event.error)
        }
    }

    /** The authorization, now at [status]. Its webhooks share its reference, so they're read in order. */
    private fun close(authorizationId: String, status: Status): Held {
        val current = held[authorizationId] ?: throw IllegalStateException("$authorizationId was closed before it was held")
        return Held(current.authorization, status, current.method).also { held[authorizationId] = it }
    }

    override fun forget(key: String) {
        held.clear()
        captures.clear()
        capturesByReference.clear()
        refunded.clear()
        answers.clear()
        sequenceNumber = 0
    }

    companion object {
        const val SUCCEEDS = "pm_card_visa"

        /** Pays like [SUCCEEDS], but every refund of the payment is refused */
        const val REFUND_FAILS = "pm_card_refundFail"

        // The whole account is one key, so one lock covers every call
        private const val ACCOUNT = "account"

        private val DECLINES = mapOf(
            "pm_card_chargeDeclined" to DeclineReason.CARD_DECLINED,
            "pm_card_chargeDeclinedInsufficientFunds" to DeclineReason.INSUFFICIENT_FUNDS,
            "pm_card_chargeDeclinedExpiredCard" to DeclineReason.EXPIRED_CARD,
            "pm_card_chargeDeclinedProcessingError" to DeclineReason.PROCESSING_ERROR
        )
    }
}
