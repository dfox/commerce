package io.dfox.commerce.infrastructure.payments

import com.github.michaelbull.result.getOrElse
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.infrastructure.avro.ProcessorAnswer
import io.dfox.commerce.infrastructure.avro.ProcessorCall
import io.dfox.commerce.infrastructure.avro.RemoteAvro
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
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.service.now
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Stands in for a card processor. Like a vendor's test mode, it decides each payment from the
 * token, which is named after one of Stripe's test payment methods, and moves no real money.
 *
 * It keeps its records as the webhooks it sends: each call it answers sends exactly one, to
 * [webhooks], and its authorizations, captures, refunds and answers are built from them and kept
 * in the store, so they survive a restart as a vendor's would. Sending a webhook is what saves the
 * call. Like a vendor, it only makes calls about the same thing take turns: authorizing takes the
 * payment's reference's lock, capturing or voiding the authorization's, and refunding the
 * capture's. Each call is answered on whichever node owns that key, so payments for different
 * checkouts are made at once, spread over the nodes. An authorization's ID is made in its
 * reference's partition, and a capture's in its authorization's, so a payment's webhooks are all
 * in one partition, kept in order and answered by one node.
 */
class FakePaymentProcessor(
    webhooks: AggregateLog<PaymentEvent> =
        AggregateLog(InMemoryEventLog(TopicSpecs.paymentWebhooks)),
    store: Store = InMemoryStore(),
    private val clock: () -> Instant = ::now
) : EventSourcedRepository<String, PaymentEvent>(webhooks, store, TopicSpecs.paymentWebhooks.key), PaymentProcessor {

    enum class Status {
        AUTHORIZED,
        CAPTURED,
        VOIDED
    }

    override suspend fun authorize(
        amount: Money,
        method: PaymentMethod,
        reference: String,
        idempotencyKey: String
    ): Result<Authorization, PaymentError> =
        when (val answer = answer(ProcessorCall.Authorize(amount, method, reference, idempotencyKey))) {
            is ProcessorAnswer.Authorized -> Ok(answer.authorization)
            is ProcessorAnswer.Refused -> Err(answer.error)
            else -> throw IllegalStateException("Authorizing was answered with $answer")
        }

    override suspend fun capture(authorizationId: String, idempotencyKey: String): Result<Capture, PaymentError> =
        when (val answer = answer(ProcessorCall.Capture(authorizationId, idempotencyKey))) {
            is ProcessorAnswer.Captured -> Ok(answer.capture)
            is ProcessorAnswer.Refused -> Err(answer.error)
            else -> throw IllegalStateException("Capturing was answered with $answer")
        }

    override suspend fun void(authorizationId: String, idempotencyKey: String): Result<Unit, PaymentError> =
        when (val answer = answer(ProcessorCall.Void(authorizationId, idempotencyKey))) {
            ProcessorAnswer.Done -> Ok(Unit)
            is ProcessorAnswer.Refused -> Err(answer.error)
            else -> throw IllegalStateException("Voiding was answered with $answer")
        }

    override suspend fun refund(
        captureId: String,
        amount: Money,
        reference: String,
        idempotencyKey: String
    ): Result<Refund, PaymentError> =
        when (val answer = answer(ProcessorCall.Refund(captureId, amount, reference, idempotencyKey))) {
            is ProcessorAnswer.Refunded -> Ok(answer.refund)
            is ProcessorAnswer.Refused -> Err(answer.error)
            else -> throw IllegalStateException("Refunding was answered with $answer")
        }

    private suspend fun answer(call: ProcessorCall): ProcessorAnswer =
        // A refusal is an answer too, so the owner never refuses a call
        save(call).getOrElse { never -> never }

    /**
     * A call is saved on the node that owns what it's about, as a shop's servers would each call a
     * vendor's one API. Its key is the one its webhook will have.
     */
    private val calls = saves(
        name = "call",
        keyOf = ::keyOfCall,
        encode = RemoteAvro::encodeCall,
        decode = RemoteAvro::decodeCall,
        encodeAnswer = RemoteAvro::encodeAnswer,
        decodeAnswer = RemoteAvro::decodeAnswer,
        family = Nothing::class
    ) { call -> save(call) }

    private fun keyOfCall(call: ProcessorCall): String =
        when (call) {
            is ProcessorCall.Authorize -> call.reference
            is ProcessorCall.Capture -> call.authorizationId
            is ProcessorCall.Void -> call.authorizationId
            is ProcessorCall.Refund -> call.captureId
        }

    /** Saves [call] as the one webhook it sends, and answers it */
    private suspend fun save(call: ProcessorCall): Result<ProcessorAnswer, Nothing> =
        saving(calls, call) {
            val answer = when (call) {
                is ProcessorCall.Authorize -> authorizeHere(call.amount, call.method, call.reference, call.idempotencyKey)
                    .mapBoth(ProcessorAnswer::Authorized, ProcessorAnswer::Refused)
                is ProcessorCall.Capture -> captureHere(call.authorizationId, call.idempotencyKey)
                    .mapBoth(ProcessorAnswer::Captured, ProcessorAnswer::Refused)
                is ProcessorCall.Void -> voidHere(call.authorizationId, call.idempotencyKey)
                    .mapBoth({ ProcessorAnswer.Done }, ProcessorAnswer::Refused)
                is ProcessorCall.Refund -> refundHere(call.captureId, call.amount, call.reference, call.idempotencyKey)
                    .mapBoth(ProcessorAnswer::Refunded, ProcessorAnswer::Refused)
            }
            Ok(answer)
        }

    private suspend fun authorizeHere(
        amount: Money,
        method: PaymentMethod,
        reference: String,
        idempotencyKey: String
    ): Result<Authorization, PaymentError> =
        once(reference, idempotencyKey) { sequenceNumber ->
            val decline = DECLINES[method.token]
            when {
                method.token == SUCCEEDS || method.token == REFUND_FAILS ->
                    PaymentAuthorized(
                        sequenceNumber,
                        createdAt = clock(),
                        reference,
                        idempotencyKey,
                        authorizationId = idWith(reference) { "auth_${Uuid.random()}" },
                        amount,
                        method
                    )
                decline != null -> failed(sequenceNumber, reference, null, idempotencyKey, PaymentDeclined(decline))
                else -> failed(sequenceNumber, reference, null, idempotencyKey, InvalidPaymentMethod(method.token))
            }
        }

    private suspend fun captureHere(authorizationId: String, idempotencyKey: String): Result<Capture, PaymentError> =
        once(authorizationId, idempotencyKey) { sequenceNumber ->
            closing(sequenceNumber, authorizationId, idempotencyKey) { authorized ->
                PaymentCaptured(
                    sequenceNumber,
                    createdAt = clock(),
                    reference = authorized.reference,
                    idempotencyKey,
                    authorizationId,
                    captureId = idWith(authorizationId) { "cap_${Uuid.random()}" },
                    amount = authorized.amount
                )
            }
        }

    private suspend fun voidHere(authorizationId: String, idempotencyKey: String): Result<Unit, PaymentError> =
        once(authorizationId, idempotencyKey) { sequenceNumber ->
            closing(sequenceNumber, authorizationId, idempotencyKey) { authorized ->
                PaymentVoided(
                    sequenceNumber,
                    createdAt = clock(),
                    reference = authorized.reference,
                    idempotencyKey,
                    authorizationId
                )
            }
        }

    /**
     * Refunds a capture, unless it was paid for with [REFUND_FAILS], whose issuer refuses every
     * refund, as Stripe's test card does
     */
    private suspend fun refundHere(
        captureId: String,
        amount: Money,
        reference: String,
        idempotencyKey: String
    ): Result<Refund, PaymentError> =
        once(captureId, idempotencyKey) { sequenceNumber ->
            val captured = store.find(CAPTURES, captureId)
            val method = captured?.let { store.find(AUTHORIZATIONS, it.authorizationId)?.method }
            val refundable = captured?.let { it.amount - (store.find(REFUNDED, captureId) ?: Money.zero(it.amount.currency)) }
            when {
                captured == null || method == null || refundable == null ->
                    failed(sequenceNumber, reference, null, idempotencyKey, CaptureNotFound(captureId))
                method.token == REFUND_FAILS -> failed(sequenceNumber, reference, null, idempotencyKey, RefundRefused(captureId))
                amount.amount > refundable.amount ->
                    failed(sequenceNumber, reference, null, idempotencyKey, RefundExceedsCapture(captureId, refundable, amount))
                else ->
                    PaymentRefunded(
                        sequenceNumber,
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
        read(reference) { Ok(store.find(CAPTURES_BY_REFERENCE, reference)?.let(::captureOf)) }

    override suspend fun findAuthorizations(reference: String): Result<List<Authorization>, PaymentError> =
        read(reference) {
            // Only a few are ever held for one payment, so one read finds them all
            val ids = store.findMembers(heldFor(reference), after = null, limit = Int.MAX_VALUE)
            val held = store.findAll(AUTHORIZATIONS, ids)
            Ok(ids.mapNotNull { held[it] }.map { Authorization(it.authorizationId, it.amount, it.reference) })
        }

    /** What has happened to the authorization, as a vendor's dashboard would show it */
    suspend fun findStatus(authorizationId: String): Status? =
        read(authorizationId) {
            when (store.find(CLOSINGS, authorizationId)) {
                is PaymentCaptured -> Status.CAPTURED
                is PaymentVoided -> Status.VOIDED
                else -> store.find(AUTHORIZATIONS, authorizationId)?.let { Status.AUTHORIZED }
            }
        }

    /** Only a held authorization can be captured or voided, and only once, which [close] decides */
    private suspend fun closing(
        sequenceNumber: Int,
        authorizationId: String,
        idempotencyKey: String,
        close: (PaymentAuthorized) -> PaymentEvent
    ): PaymentEvent {
        val authorized = store.find(AUTHORIZATIONS, authorizationId)
        return when {
            authorized == null ->
                failed(sequenceNumber, null, authorizationId, idempotencyKey, AuthorizationNotFound(authorizationId))
            store.find(CLOSINGS, authorizationId) != null ->
                failed(sequenceNumber, authorized.reference, authorizationId, idempotencyKey, AuthorizationClosed(authorizationId))
            else -> close(authorized)
        }
    }

    private fun failed(
        sequenceNumber: Int,
        reference: String?,
        authorizationId: String?,
        idempotencyKey: String,
        error: PaymentError
    ) =
        PaymentFailed(
            sequenceNumber,
            createdAt = clock(),
            reference,
            idempotencyKey,
            authorizationId,
            error
        )

    /**
     * Answers the first call with [idempotencyKey] with the webhook that [decide] makes, which is
     * given [key]'s next sequence number, and sending it, and every later call with the same
     * answer, which the webhook recorded. [key]'s lock must be held, as [save] holds it.
     */
    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> once(
        key: String,
        idempotencyKey: String,
        decide: suspend (Int) -> PaymentEvent
    ): Result<T, PaymentError> {
        val answered = store.find(ANSWERS, idempotencyKey) ?: run {
            val next = (store.find(LATEST, key)?.sequenceNumber ?: 0) + 1
            decide(next).also { record(it) }
        }
        return answerOf(answered) as Result<T, PaymentError>
    }

    /** The answer that [event] recorded, as the call that sent it returned it */
    private fun answerOf(event: PaymentEvent): Result<Any, PaymentError> =
        when (event) {
            is PaymentAuthorized -> Ok(Authorization(event.authorizationId, event.amount, event.reference))
            is PaymentCaptured -> Ok(captureOf(event))
            is PaymentVoided -> Ok(Unit)
            is PaymentRefunded -> Ok(Refund(event.refundId, event.captureId, event.amount))
            is PaymentFailed -> Err(event.error)
        }

    private fun captureOf(event: PaymentCaptured) = Capture(event.captureId, event.authorizationId, event.amount)

    override suspend fun readAhead(events: List<PaymentEvent>, batch: StoreBatch) {
        batch.readAhead(LATEST, events.map(keyOf))
        batch.readAhead(AUTHORIZATIONS, events.mapNotNull { event ->
            when (event) {
                is PaymentCaptured -> event.authorizationId
                is PaymentVoided -> event.authorizationId
                else -> null
            }
        })
        batch.readAhead(REFUNDED, events.filterIsInstance<PaymentRefunded>().map { it.captureId })
    }

    override suspend fun apply(event: PaymentEvent, batch: StoreBatch) {
        val key = keyOf(event)
        if ((batch.find(LATEST, key)?.sequenceNumber ?: 0) < event.sequenceNumber) {
            batch.put(LATEST, key, event)
        }
        batch.put(ANSWERS, event.idempotencyKey, event)
        when (event) {
            is PaymentAuthorized -> {
                batch.put(AUTHORIZATIONS, event.authorizationId, event)
                batch.index(heldFor(event.reference), event.authorizationId)
            }
            is PaymentCaptured -> {
                close(event.authorizationId, event, batch)
                batch.put(CAPTURES, event.captureId, event)
                batch.put(CAPTURES_BY_REFERENCE, event.reference, event)
            }
            is PaymentVoided -> close(event.authorizationId, event, batch)
            is PaymentRefunded -> {
                val refunded = batch.find(REFUNDED, event.captureId)
                batch.put(REFUNDED, event.captureId, refunded?.let { it + event.amount } ?: event.amount)
            }
            is PaymentFailed -> Unit
        }
    }

    /** Records [closing] as what happened to the authorization. Its webhooks share its partition, so they're read in order. */
    private suspend fun close(authorizationId: String, closing: PaymentEvent, batch: StoreBatch) {
        val authorized = batch.find(AUTHORIZATIONS, authorizationId)
            ?: throw IllegalStateException("$authorizationId was closed before it was held")
        batch.put(CLOSINGS, authorizationId, closing)
        batch.unindex(heldFor(authorized.reference), authorizationId)
    }

    companion object {
        const val SUCCEEDS = "pm_card_visa"

        /** Pays like [SUCCEEDS], but every refund of the payment is refused */
        const val REFUND_FAILS = "pm_card_refundFail"

        /** Each call's webhook by its idempotency key, so that repeating a call answers it again */
        val ANSWERS = ValueSpec<PaymentEvent>("payment-answers")
        val AUTHORIZATIONS = ValueSpec<PaymentAuthorized>("payment-authorizations")

        /** What closed each authorization: its capture or its void */
        val CLOSINGS = ValueSpec<PaymentEvent>("payment-closings")
        val CAPTURES = ValueSpec<PaymentCaptured>("payment-captures")
        val CAPTURES_BY_REFERENCE = ValueSpec<PaymentCaptured>("payment-captures-by-reference")

        /** How much of each capture has gone back */
        val REFUNDED = ValueSpec<Money>("payment-refunded")

        /** The authorizations still held for the payment named [reference] */
        private fun heldFor(reference: String) = "payment-held:$reference"

        /** Each key's latest webhook, whose sequence number the next one with that key follows */
        val LATEST = ValueSpec<PaymentEvent>("payment-latest")

        private val DECLINES = mapOf(
            "pm_card_chargeDeclined" to DeclineReason.CARD_DECLINED,
            "pm_card_chargeDeclinedInsufficientFunds" to DeclineReason.INSUFFICIENT_FUNDS,
            "pm_card_chargeDeclinedExpiredCard" to DeclineReason.EXPIRED_CARD,
            "pm_card_chargeDeclinedProcessingError" to DeclineReason.PROCESSING_ERROR
        )
    }
}
