package io.dfox.commerce.service.payments

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.Refund
import io.dfox.commerce.domain.payments.RefundAlreadyRecorded
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.domain.payments.RefundRepository
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.payments.published.RefundRejected
import io.dfox.commerce.domain.payments.published.RefundSucceeded
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.payments.RefundServiceError.PaymentRefused
import io.dfox.commerce.service.coVerifyCalled
import io.mockk.coEvery
import io.mockk.MockKMatcherScope
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RefundServiceTest {

    private val paymentProcessor = mockk<PaymentProcessor>()
    private val refundRepository = mockk<RefundRepository>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val service = RefundService(paymentProcessor, refundRepository, serviceLog)

    private val amount = Money.usd(1000).unwrap()
    private val request = RefundRequested(OrderId.random(), ReturnId.random(), captureId = "capture-1", amount)
    private val reference = request.returnId.toString()

    // Every outcome the refund repository saved, in order
    private val saves = mutableListOf<PaymentsIntegrationEvent>()

    init {
        // A request with no outcome yet, whose outcome is recorded once it has one
        coEvery { refundRepository.findByReference(reference) } returns null
        coEvery { refundRepository.save(capture(saves)) } returns Ok(Unit)
    }

    /** Refunding what [request] asks for, once, however many times it's handled */
    private suspend fun MockKMatcherScope.refunding() =
        paymentProcessor.refund("capture-1", amount, reference, idempotencyKey = "$reference:refund")

    @Test
    fun `refunds what sales asks for once and records that it succeeded`() = runBlocking {
        coEvery { refunding() } returns Ok(Refund(id = "refund-1", captureId = "capture-1", amount))

        service.handle(request).unwrap()

        assertEquals(listOf<PaymentsIntegrationEvent>(RefundSucceeded(reference, refundId = "refund-1", amount)), saves)
    }

    @Test
    fun `a request that already has an outcome is not refunded again`() = runBlocking {
        coEvery { refundRepository.findByReference(reference) } returns RefundRejected(reference)

        service.handle(request).unwrap()

        coVerifyCalled(times = 0) { paymentProcessor.refund(any(), any(), any(), any()) }
        coVerifyCalled(times = 0) { refundRepository.save(any()) }
    }

    @Test
    fun `a refusal is recorded for sales to deal with`() = runBlocking {
        coEvery { refunding() } returns Err(RefundRefused("capture-1"))

        service.handle(request).unwrap()

        assertEquals(listOf<PaymentsIntegrationEvent>(RefundRejected(reference)), saves)
    }

    @Test
    fun `an outcome another run recorded first leaves it recorded`() = runBlocking {
        coEvery { refunding() } returns Err(RefundRefused("capture-1"))
        coEvery { refundRepository.save(RefundRejected(reference)) } returns Err(RefundAlreadyRecorded(reference))

        service.handle(request).unwrap()
    }

    @Test
    fun `an unavailable processor is an error so the request is handled again`() = runBlocking {
        coEvery { refunding() } returns Err(PaymentUnavailable)

        assertEquals(PaymentRefused(PaymentUnavailable), service.handle(request).getError())
        coVerifyCalled { serviceLog.recordError(PaymentRefused(PaymentUnavailable)) }
        coVerifyCalled(times = 0) { refundRepository.save(any()) }
    }

    @Test
    fun `a refusal that sales could only cause by asking for the wrong refund is a bug`() = runBlocking {
        val refused = RefundExceedsCapture("capture-1", refundable = Money.usd(500).unwrap(), requested = amount)
        coEvery { refunding() } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { service.handle(request) }

        assertEquals("Could not refund $reference: $refused", error.message)
        coVerifyCalled(times = 0) { refundRepository.save(any()) }
    }
}
