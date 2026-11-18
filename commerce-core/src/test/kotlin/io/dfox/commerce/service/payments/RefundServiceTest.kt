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
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.domain.payments.RefundRepository
import io.dfox.commerce.domain.payments.published.RefundRejected
import io.dfox.commerce.domain.payments.published.RefundSucceeded
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.payments.RefundServiceError.PaymentRefused
import io.dfox.commerce.service.coVerifyCalled
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class RefundServiceTest {

    private val paymentProcessor = mockk<PaymentProcessor>()
    private val refundRepository = mockk<RefundRepository>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val service = RefundService(paymentProcessor, refundRepository, serviceLog)

    private val amount = Money.usd(1000).unwrap()
    private val request = RefundRequested(OrderId.random(), ReturnId.random(), captureId = "capture-1", amount)
    private val reference = request.returnId.toString()

    init {
        // A request with no outcome yet, whose outcome is recorded once it has one
        coEvery { refundRepository.findByReference(reference) } returns null
        coEvery { refundRepository.save(any()) } returns Ok(Unit)
    }

    @Test
    fun testRefundsWhatSalesAsksForOnceAndRecordsThatItSucceeded() = runBlocking {
        coEvery { paymentProcessor.refund("capture-1", amount, reference, "$reference:refund") } returns
            Ok(Refund(id = "refund-1", captureId = "capture-1", amount))

        service.handle(request).unwrap()

        coVerifyCalled { refundRepository.save(RefundSucceeded(reference, refundId = "refund-1", amount)) }
    }

    @Test
    fun testARequestThatAlreadyHasAnOutcomeIsNotRefundedAgain() = runBlocking {
        coEvery { refundRepository.findByReference(reference) } returns RefundRejected(reference)

        service.handle(request).unwrap()

        coVerifyCalled(times = 0) { paymentProcessor.refund(any(), any(), any(), any()) }
        coVerifyCalled(times = 0) { refundRepository.save(any()) }
    }

    @Test
    fun testARefusalIsRecordedForSalesToDealWith() = runBlocking {
        coEvery { paymentProcessor.refund(any(), any(), any(), any()) } returns Err(RefundRefused("capture-1"))

        service.handle(request).unwrap()

        coVerifyCalled { refundRepository.save(RefundRejected(reference)) }
    }

    @Test
    fun testAnOutcomeAnotherRunRecordedFirstLeavesItRecorded() = runBlocking {
        coEvery { paymentProcessor.refund(any(), any(), any(), any()) } returns Err(RefundRefused("capture-1"))
        coEvery { refundRepository.save(any()) } returns Err(RefundAlreadyRecorded(reference))

        service.handle(request).unwrap()
    }

    @Test
    fun testAnUnavailableProcessorIsAnErrorSoTheRequestIsHandledAgain() = runBlocking {
        coEvery { paymentProcessor.refund(any(), any(), any(), any()) } returns Err(PaymentUnavailable)

        assertEquals(PaymentRefused(PaymentUnavailable), service.handle(request).getError())
        coVerifyCalled { serviceLog.recordError(PaymentRefused(PaymentUnavailable)) }
        coVerifyCalled(times = 0) { refundRepository.save(any()) }
    }
}
