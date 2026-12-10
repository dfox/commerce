package io.dfox.commerce.infrastructure.payments

import io.dfox.commerce.infrastructure.messaging.kafka.TestLogs
import io.dfox.commerce.infrastructure.messaging.kafka.payments.StreamsPaymentProcessor
import java.math.BigDecimal
import java.util.Currency
import kotlin.test.AfterTest
import io.dfox.commerce.domain.payments.CaptureNotFound
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.PaymentRefunded
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.Money
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentVoided
import kotlin.test.assertIs
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import io.dfox.commerce.infrastructure.messaging.events
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class PaymentProcessorTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    // The processor makes its webhooks at the logs' time
    private val logs = TestLogs(partitions = 1, clock = { at })
    private val aggregates = logs.aggregates()

    @AfterTest
    fun closeLogs() = logs.close()
    private val webhooks = logs.log(TopicSpecs.paymentWebhooks)
    private val processor = StreamsPaymentProcessor(aggregates)
    private val amount = Money.usd(1999).unwrap()

    private companion object {
        const val REFERENCE = "checkout-1"
    }

    private suspend fun authorized() = processor.authorize(
        amount,
        method = succeedingCard,
        reference = REFERENCE,
        idempotencyKey = "authorize"
    ).unwrap()

    @Test
    fun `authorizes the succeeding card then captures it`() = runBlocking {
        val authorization = authorized()

        assertEquals(amount, authorization.amount)
        assertEquals(StreamsPaymentProcessor.Status.AUTHORIZED, processor.findStatus(authorization.id))

        val capture = processor.capture(authorization.id, "capture").unwrap()

        assertEquals(authorization.id, capture.authorizationId)
        assertEquals(amount, capture.amount)
        assertEquals(StreamsPaymentProcessor.Status.CAPTURED, processor.findStatus(authorization.id))
    }

    @Test
    fun `declines each test card for its reason`() = runBlocking {
        mapOf(
            "pm_card_chargeDeclined" to DeclineReason.CARD_DECLINED,
            "pm_card_chargeDeclinedInsufficientFunds" to DeclineReason.INSUFFICIENT_FUNDS,
            "pm_card_chargeDeclinedExpiredCard" to DeclineReason.EXPIRED_CARD,
            "pm_card_chargeDeclinedProcessingError" to DeclineReason.PROCESSING_ERROR
        ).forEach { (token, reason) ->
            assertEquals(
                PaymentDeclined(reason),
                processor.authorize(
                    amount,
                    method = PaymentMethod(token),
                    reference = REFERENCE,
                    idempotencyKey = "authorize $token"
                ).getError(),
                token
            )
        }
    }

    @Test
    fun `rejects a token it does not know`() = runBlocking {
        assertEquals(
            InvalidPaymentMethod("pm_card_unknown"),
            processor.authorize(
                amount,
                method = PaymentMethod("pm_card_unknown"),
                reference = REFERENCE,
                idempotencyKey = "authorize"
            ).getError()
        )
    }

    @Test
    fun `the same key returns the first result rather than holding again`() = runBlocking {
        val first = authorized()

        assertEquals(first, authorized())
        assertNotEquals(
            first,
            processor.authorize(
                amount,
                method = succeedingCard,
                reference = REFERENCE,
                idempotencyKey = "another attempt"
            ).unwrap()
        )

        val capture = processor.capture(first.id, "capture").unwrap()
        assertEquals(capture, processor.capture(first.id, "capture").unwrap())
    }

    @Test
    fun `a hold can only be closed once`() = runBlocking {
        val authorization = authorized()

        processor.void(authorization.id, "void").unwrap()

        assertEquals(StreamsPaymentProcessor.Status.VOIDED, processor.findStatus(authorization.id))
        assertEquals(AuthorizationClosed(authorization.id), processor.capture(authorization.id, "capture").getError())
        assertEquals(AuthorizationClosed(authorization.id), processor.void(authorization.id, "void again").getError())
    }

    @Test
    fun `finds only the authorizations still holding money for a payment`() = runBlocking {
        val captured = authorized()
        val voided = processor.authorize(amount, succeedingCard, REFERENCE, idempotencyKey = "authorize 2").unwrap()
        val held = processor.authorize(amount, succeedingCard, REFERENCE, idempotencyKey = "authorize 3").unwrap()
        val _ = processor.authorize(amount, succeedingCard, reference = "checkout-2", idempotencyKey = "authorize 4").unwrap()
        val _ = processor.capture(captured.id, "capture").unwrap()
        processor.void(voided.id, "void").unwrap()

        assertEquals(listOf(held), processor.findAuthorizations(REFERENCE).unwrap())
        assertEquals(emptyList(), processor.findAuthorizations("checkout-unknown").unwrap())
    }

    @Test
    fun `an unknown authorization is not found`() = runBlocking {
        assertEquals(AuthorizationNotFound("auth_unknown"), processor.capture("auth_unknown", "capture").getError())
        assertEquals(AuthorizationNotFound("auth_unknown"), processor.void("auth_unknown", "void").getError())
        assertNull(processor.findStatus("auth_unknown"))
    }

    @Test
    fun `publishes what it did under the caller's reference`() = runBlocking {
        val authorization = authorized()
        val capture = processor.capture(authorization.id, "capture").unwrap()

        assertEquals(
            listOf(
                PaymentAuthorized(
                    sequenceNumber = 1,
                    createdAt = at,
                    reference = REFERENCE,
                    idempotencyKey = "authorize",
                    authorizationId = authorization.id,
                    amount,
                    method = succeedingCard
                ),
                PaymentCaptured(
                    sequenceNumber = 1,
                    createdAt = at,
                    reference = REFERENCE,
                    idempotencyKey = "capture",
                    authorizationId = authorization.id,
                    captureId = capture.id,
                    amount
                )
            ),
            webhooks.sent()
        )
        assertEquals(REFERENCE, authorization.reference)
    }

    @Test
    fun `a repeated call publishes nothing`() = runBlocking {
        val authorization = authorized()
        val _ = authorized()
        processor.void(authorization.id, "void").unwrap()
        processor.void(authorization.id, "void").unwrap()

        assertEquals(2, webhooks.sent().size)
        assertIs<PaymentVoided>(webhooks.sent().last())
        Unit
    }

    @Test
    fun `publishes each failure as an error`() = runBlocking {
        val authorization = authorized()
        processor.void(authorization.id, "void").unwrap()

        val _ = processor.authorize(
            amount,
            method = PaymentMethod("pm_card_chargeDeclined"),
            reference = REFERENCE,
            idempotencyKey = "declined"
        ).getError()
        val _ = processor.capture(authorization.id, "capture after void").getError()
        val _ = processor.capture("auth_unknown", "unknown").getError()

        assertEquals(
            listOf(
                // The payment's second webhook
                PaymentFailed(
                    sequenceNumber = 2,
                    createdAt = at,
                    reference = REFERENCE,
                    idempotencyKey = "declined",
                    authorizationId = null,
                    error = PaymentDeclined(DeclineReason.CARD_DECLINED)
                ),
                // The authorization's second
                PaymentFailed(
                    sequenceNumber = 2,
                    createdAt = at,
                    reference = REFERENCE,
                    idempotencyKey = "capture after void",
                    authorizationId = authorization.id,
                    error = AuthorizationClosed(authorization.id)
                ),
                PaymentFailed(
                    sequenceNumber = 1,
                    createdAt = at,
                    reference = null,
                    idempotencyKey = "unknown",
                    authorizationId = "auth_unknown",
                    error = AuthorizationNotFound("auth_unknown")
                )
            ),
            webhooks.sent().filterIsInstance<PaymentFailed>()
        )
    }

    @Test
    fun `refunds part of a capture and publishes it`() = runBlocking {
        val capture = processor.paid(amount)
        val part = Money.usd(500).unwrap()

        val refund = processor.refund(capture.id, part, reference = "return-1", idempotencyKey = "refund").unwrap()

        assertEquals(part, refund.amount)
        assertEquals(
            PaymentRefunded(
                sequenceNumber = 1,
                createdAt = at,
                reference = "return-1",
                idempotencyKey = "refund",
                captureId = capture.id,
                refundId = refund.id,
                amount = part
            ),
            webhooks.sent().last()
        )
    }

    @Test
    fun `a repeated refund returns the first and pays once`() = runBlocking {
        val capture = processor.paid(amount)

        val first = processor.refund(capture.id, amount, reference = "return-1", idempotencyKey = "refund").unwrap()
        val again = processor.refund(capture.id, amount, reference = "return-1", idempotencyKey = "refund").unwrap()

        assertEquals(first, again)
        assertEquals(1, webhooks.sent().count { it is PaymentRefunded })
    }

    @Test
    fun `refuses to refund more than is left of the capture`() = runBlocking {
        val capture = processor.paid(amount)
        val _ = processor.refund(capture.id, Money.usd(1500).unwrap(), reference = "return-1", idempotencyKey = "first").unwrap()

        assertEquals(
            RefundExceedsCapture(capture.id, refundable = Money.usd(499).unwrap(), requested = Money.usd(500).unwrap()),
            processor.refund(capture.id, Money.usd(500).unwrap(), reference = "return-2", idempotencyKey = "second").getError()
        )
    }

    @Test
    fun `refuses a refund in another currency than the capture's`() = runBlocking {
        val capture = processor.paid(amount)
        val euros = Money.of(BigDecimal("1.00"), Currency.getInstance("EUR")).unwrap()

        assertEquals(
            RefundExceedsCapture(capture.id, refundable = amount, requested = euros),
            processor.refund(capture.id, euros, reference = "return-1", idempotencyKey = "refund").getError()
        )
    }

    @Test
    fun `the refund failing card pays but refuses refunds`() = runBlocking {
        val capture = processor.paid(amount, refundFailingCard)

        assertEquals(
            RefundRefused(capture.id),
            processor.refund(capture.id, amount, reference = "return-1", idempotencyKey = "refund").getError()
        )
        assertEquals(
            CaptureNotFound("cap_unknown"),
            processor.refund("cap_unknown", amount, reference = "return-1", idempotencyKey = "unknown").getError()
        )
    }

    @Test
    fun `keeps every webhook of a payment in one partition`() = runBlocking {
        // Enough partitions that a payment's webhooks would spread across them if they weren't kept together
        TestLogs(partitions = 8).use { eight ->
            val partitioned = eight.log(TopicSpecs.paymentWebhooks)
            val processor = StreamsPaymentProcessor(eight.aggregates())
            val authorization = processor.authorize(amount, succeedingCard, REFERENCE, idempotencyKey = "authorize").unwrap()
            val capture = processor.capture(authorization.id, "capture").unwrap()
            val _ = processor.void(authorization.id, "void").getError()
            val _ = processor.refund(capture.id, Money.usd(500).unwrap(), reference = "return-1", idempotencyKey = "refund").unwrap()
            val _ = processor.refund(capture.id, amount, reference = "return-2", idempotencyKey = "too much").getError()

            assertEquals(5, partitioned.events().size)
            assertEquals(setOf(partitioned.streamOfKey(REFERENCE)), partitioned.events().map(partitioned::streamOf).toSet())
        }
    }
}
