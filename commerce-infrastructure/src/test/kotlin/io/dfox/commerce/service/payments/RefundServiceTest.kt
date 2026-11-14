package io.dfox.commerce.service.payments

import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.payments.PaymentRefunded
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.Refund
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.payments.published.RefundRejected
import io.dfox.commerce.domain.payments.published.RefundSucceeded
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.infrastructure.payments.EventSourcedRefundRepository
import io.dfox.commerce.infrastructure.payments.paid
import io.dfox.commerce.infrastructure.payments.refundFailingCard
import io.dfox.commerce.service.payments.RefundServiceError.PaymentRefused
import io.dfox.commerce.infrastructure.payments.sent
import io.dfox.commerce.infrastructure.payments.webhooks
import io.dfox.commerce.service.RecordingServiceLog
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.messaging.storeIn

class RefundServiceTest {

    private val servers = TestServers(partitions = 1)

    @AfterTest
    fun closeServers() = servers.close()

    private val webhooks = servers.webhooks()
    private val processor = FakePaymentProcessor(storeIn(webhooks), servers.store)
    private val paymentsLog = servers.log(TopicSpecs.payments)
    private val amount = Money.usd(1000).unwrap()

    private fun service(payments: PaymentProcessor = processor) = RefundService(payments, EventSourcedRefundRepository(storeIn(paymentsLog), servers.store), RecordingServiceLog())

    private suspend fun requestFor(captureId: String) =
        RefundRequested(OrderId.random(), ReturnId.random(), captureId, amount)

    private suspend fun published() = paymentsLog.events()

    @Test
    fun testRefundsOnceAndPublishesItHoweverOftenItIsAsked() = runBlocking {
        val request = requestFor(processor.paid(amount).id)
        val service = service()

        service.handle(request).unwrap()
        service.handle(request).unwrap()

        assertEquals(1, webhooks.sent().count { it is PaymentRefunded })
        val succeeded = assertIs<RefundSucceeded>(published().single())
        assertEquals(request.returnId.toString(), succeeded.reference)
        assertEquals(amount, succeeded.amount)
    }

    @Test
    fun testPublishesARefusalForSalesToDealWith() = runBlocking {
        val request = requestFor(processor.paid(amount, refundFailingCard).id)

        service().handle(request).unwrap()

        assertEquals(listOf(RefundRejected(request.returnId.toString())), published())
    }

    @Test
    fun testAnUnavailableProcessorIsAnErrorSoTheRequestIsHandledAgain() = runBlocking {
        val request = requestFor(processor.paid(amount).id)
        val down = object : PaymentProcessor by processor {
            override suspend fun refund(captureId: String, amount: Money, reference: String, idempotencyKey: String): Result<Refund, PaymentError> =
                Err(PaymentUnavailable)
        }

        assertEquals(PaymentRefused(PaymentUnavailable), service(down).handle(request).getError())
        assertEquals(emptyList(), published())
    }
}
