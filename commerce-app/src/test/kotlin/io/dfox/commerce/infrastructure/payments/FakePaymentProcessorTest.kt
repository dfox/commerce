package io.dfox.commerce.infrastructure.payments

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
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentVoided
import kotlin.test.assertIs
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class FakePaymentProcessorTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val webhooks = webhooks()
    private val processor = FakePaymentProcessor(webhooks) { at }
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
                    authorizationId = authorization.id,
                    amount
                ),
                PaymentCaptured(
                    sequenceNumber = 2,
                    createdAt = at,
                    reference = REFERENCE,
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

        assertEquals(listOf(1, 2), webhooks.sent().map { it.sequenceNumber })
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
                PaymentFailed(
                    sequenceNumber = 3,
                    createdAt = at,
                    reference = REFERENCE,
                    authorizationId = null,
                    error = PaymentDeclined(DeclineReason.CARD_DECLINED)
                ),
                PaymentFailed(
                    sequenceNumber = 4,
                    createdAt = at,
                    reference = REFERENCE,
                    authorizationId = authorization.id,
                    error = AuthorizationClosed(authorization.id)
                ),
                PaymentFailed(
                    sequenceNumber = 5,
                    createdAt = at,
                    reference = null,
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
                sequenceNumber = 3,
                createdAt = at,
                reference = "return-1",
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
}
