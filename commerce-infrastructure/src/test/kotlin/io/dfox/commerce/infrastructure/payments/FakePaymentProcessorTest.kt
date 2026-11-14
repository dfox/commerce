package io.dfox.commerce.infrastructure.payments

import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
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
import io.dfox.commerce.infrastructure.messaging.storeIn
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentVoided
import kotlin.test.assertIs
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.messaging.LogPosition
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.domain.payments.PaymentEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class FakePaymentProcessorTest {

    private val servers = TestServers(partitions = 1)

    @AfterTest
    fun closeServers() = servers.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val webhooks = servers.webhooks()
    private val processor = FakePaymentProcessor(storeIn(webhooks), servers.store) { at }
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
    fun testAuthorizesTheSucceedingCardThenCapturesIt() = runBlocking {
        val authorization = authorized()

        assertEquals(amount, authorization.amount)
        assertEquals(FakePaymentProcessor.Status.AUTHORIZED, processor.findStatus(authorization.id))

        val capture = processor.capture(authorization.id, "capture").unwrap()

        assertEquals(authorization.id, capture.authorizationId)
        assertEquals(amount, capture.amount)
        assertEquals(FakePaymentProcessor.Status.CAPTURED, processor.findStatus(authorization.id))
    }

    @Test
    fun testDeclinesEachTestCardForItsReason() = runBlocking {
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
    fun testRejectsATokenItDoesNotKnow() = runBlocking {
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
    fun testTheSameKeyReturnsTheFirstResultRatherThanHoldingAgain() = runBlocking {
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
    fun testAHoldCanOnlyBeClosedOnce() = runBlocking {
        val authorization = authorized()

        processor.void(authorization.id, "void").unwrap()

        assertEquals(FakePaymentProcessor.Status.VOIDED, processor.findStatus(authorization.id))
        assertEquals(AuthorizationClosed(authorization.id), processor.capture(authorization.id, "capture").getError())
        assertEquals(AuthorizationClosed(authorization.id), processor.void(authorization.id, "void again").getError())
    }

    @Test
    fun testFindsOnlyTheAuthorizationsStillHoldingMoneyForAPayment() = runBlocking {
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
    fun testAnUnknownAuthorizationIsNotFound() = runBlocking {
        assertEquals(AuthorizationNotFound("auth_unknown"), processor.capture("auth_unknown", "capture").getError())
        assertEquals(AuthorizationNotFound("auth_unknown"), processor.void("auth_unknown", "void").getError())
        assertNull(processor.findStatus("auth_unknown"))
    }

    @Test
    fun testPublishesWhatItDidUnderTheCallersReference() = runBlocking {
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
    fun testARepeatedCallPublishesNothing() = runBlocking {
        val authorization = authorized()
        val _ = authorized()
        processor.void(authorization.id, "void").unwrap()
        processor.void(authorization.id, "void").unwrap()

        assertEquals(2, webhooks.sent().size)
        assertIs<PaymentVoided>(webhooks.sent().last())
        Unit
    }

    @Test
    fun testPublishesEachFailureAsAnError() = runBlocking {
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
    fun testRefundsPartOfACaptureAndPublishesIt() = runBlocking {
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
    fun testARepeatedRefundReturnsTheFirstAndPaysOnce() = runBlocking {
        val capture = processor.paid(amount)

        val first = processor.refund(capture.id, amount, reference = "return-1", idempotencyKey = "refund").unwrap()
        val again = processor.refund(capture.id, amount, reference = "return-1", idempotencyKey = "refund").unwrap()

        assertEquals(first, again)
        assertEquals(1, webhooks.sent().count { it is PaymentRefunded })
    }

    @Test
    fun testRefusesToRefundMoreThanIsLeftOfTheCapture() = runBlocking {
        val capture = processor.paid(amount)
        val _ = processor.refund(capture.id, Money.usd(1500).unwrap(), reference = "return-1", idempotencyKey = "first").unwrap()

        assertEquals(
            RefundExceedsCapture(capture.id, refundable = Money.usd(499).unwrap(), requested = Money.usd(500).unwrap()),
            processor.refund(capture.id, Money.usd(500).unwrap(), reference = "return-2", idempotencyKey = "second").getError()
        )
    }

    @Test
    fun testTheRefundFailingCardPaysButRefusesRefunds() = runBlocking {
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
    fun testAnotherCopyRebuiltFromItsWebhooksAnswersAsTheFirstDid() = runBlocking {
        val authorization = authorized()
        val capture = processor.capture(authorization.id, "capture").unwrap()
        val failing = processor.paid(amount, refundFailingCard)
        val _ = processor.refund(capture.id, Money.usd(500).unwrap(), reference = "return-1", idempotencyKey = "refund").unwrap()
        val sent = webhooks.sent().size

        val rebuilt = FakePaymentProcessor(storeIn(webhooks), servers.store) { at }

        assertEquals(FakePaymentProcessor.Status.CAPTURED, rebuilt.findStatus(authorization.id))
        // The same call gets the same answer, and sends nothing
        assertEquals(capture, rebuilt.capture(authorization.id, "capture").unwrap())
        assertEquals(sent, webhooks.sent().size)
        // It knows the card, and how much of the capture is left
        assertEquals(RefundRefused(failing.id), rebuilt.refund(failing.id, amount, "return-2", "refund 2").getError())
        assertEquals(
            RefundExceedsCapture(capture.id, refundable = Money.usd(1499).unwrap(), requested = amount),
            rebuilt.refund(capture.id, amount, "return-3", "refund 3").getError()
        )
        assertEquals(sent + 3, rebuilt.refund(capture.id, Money.usd(1499).unwrap(), "return-4", "refund 4").let { webhooks.sent().size })
    }

    @Test
    fun testKeepsEveryWebhookOfAPaymentInOnePartition() = runBlocking {
        // Enough partitions that a payment's webhooks would spread across them if they weren't kept together
        TestServers(partitions = 8).use { eight ->
            val partitioned = eight.log(TopicSpecs.paymentWebhooks)
            val processor = FakePaymentProcessor(storeIn(partitioned), eight.store) { at }
            val authorization = processor.authorize(amount, succeedingCard, REFERENCE, idempotencyKey = "authorize").unwrap()
            val capture = processor.capture(authorization.id, "capture").unwrap()
            val _ = processor.void(authorization.id, "void").getError()
            val _ = processor.refund(capture.id, Money.usd(500).unwrap(), reference = "return-1", idempotencyKey = "refund").unwrap()
            val _ = processor.refund(capture.id, amount, reference = "return-2", idempotencyKey = "too much").getError()

            assertEquals(5, partitioned.events().size)
            assertEquals(setOf(partitioned.streamOfKey(REFERENCE)), partitioned.events().map(partitioned::streamOf).toSet())
        }
    }

    @Test
    fun testACallDoesNotWaitForOneAboutAnotherPayment() = runBlocking {
        val slow = SlowLog(servers.webhooks(), reference = REFERENCE)
        val processor = FakePaymentProcessor(storeIn(slow), servers.store) { at }

        val waiting = async(Dispatchers.Default) {
            processor.authorize(amount, succeedingCard, REFERENCE, idempotencyKey = "slow")
        }
        slow.reached.await()
        val other = withTimeout(5.seconds) {
            processor.authorize(amount, succeedingCard, reference = "checkout-2", idempotencyKey = "other").unwrap()
        }
        slow.release.complete(Unit)

        assertEquals("checkout-2", other.reference)
        assertEquals(REFERENCE, waiting.await().unwrap().reference)
    }

    /** Simulates a slow write for one payment: its webhook waits to be written until [release] completes */
    private class SlowLog(
        private val delegate: EventLog<PaymentEvent>,
        private val reference: String
    ) : EventLog<PaymentEvent> by delegate {
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        override suspend fun publish(event: PaymentEvent, epoch: Long): LogPosition {
            if (event.reference == reference) {
                reached.complete(Unit)
                release.await()
            }
            return delegate.publish(event, epoch)
        }
    }
}
