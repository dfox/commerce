package io.dfox.commerce.infrastructure.payments

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.Authorization
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.payments.PaymentRefunded
import io.dfox.commerce.domain.payments.PaymentVoided
import io.dfox.commerce.domain.payments.Refund
import io.dfox.commerce.infrastructure.avro.ProcessorAnswer
import io.dfox.commerce.infrastructure.avro.ProcessorCall
import io.dfox.commerce.infrastructure.avro.RemoteAvro
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.EventSourcedRepository
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import io.dfox.commerce.infrastructure.payments.fake.PaymentRecords
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec
import io.dfox.commerce.service.now
import kotlin.time.Instant

/**
 * Stands in for a card processor, answering each call as [FakeProcessorRules] says, from the
 * records it keeps in the store.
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
    webhooks: AggregateLog<PaymentEvent>,
    store: Store,
    private val clock: () -> Instant = ::now
) : EventSourcedRepository<String, PaymentEvent>(webhooks, store, TopicSpecs.paymentWebhooks.key), PaymentProcessor {

    enum class Status {
        AUTHORIZED,
        CAPTURED,
        VOIDED
    }

    private val rules = FakeProcessorRules { key, random -> idWith(key, random) }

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
        keyOf = FakeProcessorRules::keyOf,
        encode = RemoteAvro::encodeCall,
        decode = RemoteAvro::decodeCall,
        encodeAnswer = RemoteAvro::encodeAnswer,
        decodeAnswer = RemoteAvro::decodeAnswer,
        family = Nothing::class
    ) { call -> save(call) }

    /** Saves [call] as the one webhook it sends, unless an earlier call with its idempotency key sent it, and answers it */
    private suspend fun save(call: ProcessorCall): Result<ProcessorAnswer, Nothing> =
        saving(calls, call) {
            val webhook = rules.webhookFor(call, records, clock())
            if (webhook.isNew) {
                record(webhook.event)
            }
            Ok(FakeProcessorRules.answerOf(webhook.event))
        }

    /** What the store holds, as the rules read it, while [save] holds the call's key's lock */
    private val records = object : PaymentRecords {
        override suspend fun findAnswer(idempotencyKey: String) = store.find(ANSWERS, idempotencyKey)

        override suspend fun findLatest(key: String) = store.find(LATEST, key)

        override suspend fun findAuthorization(authorizationId: String) = store.find(AUTHORIZATIONS, authorizationId)

        override suspend fun findClosing(authorizationId: String) = store.find(CLOSINGS, authorizationId)

        override suspend fun findCapture(captureId: String) = store.find(CAPTURES, captureId)

        override suspend fun findRefunded(captureId: String) = store.find(REFUNDED, captureId)
    }

    override suspend fun findCapture(reference: String): Result<Capture?, PaymentError> =
        read(reference) { Ok(store.find(CAPTURES_BY_REFERENCE, reference)?.let(FakeProcessorRules::captureOf)) }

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
        const val SUCCEEDS = FakeProcessorRules.SUCCEEDS

        const val REFUND_FAILS = FakeProcessorRules.REFUND_FAILS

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
    }
}
