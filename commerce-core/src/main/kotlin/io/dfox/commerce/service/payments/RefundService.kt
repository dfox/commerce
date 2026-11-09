package io.dfox.commerce.service.payments

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.mapBoth
import com.github.michaelbull.result.onErr
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.CaptureNotFound
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.domain.payments.RefundRepository
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.payments.published.RefundRejected
import io.dfox.commerce.domain.payments.published.RefundSucceeded
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.service.eventFlow
import io.dfox.commerce.service.payments.RefundServiceError.PaymentRefused
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Payments' part in returns: it refunds what sales asks for, and records what came of it, which
 * publishes it back to sales. It reacts to sales' events rather than being called by sales.
 */
class RefundService(
    private val paymentProcessor: PaymentProcessor,
    private val refundRepository: RefundRepository
) {
    private val _errors = eventFlow<RefundServiceError>()

    val errors: SharedFlow<RefundServiceError> = _errors.asSharedFlow()

    /** Handles one of sales' events, of which only a refund request matters here */
    suspend fun handle(event: SalesIntegrationEvent): Result<Unit, RefundServiceError> =
        when (event) {
            is RefundRequested -> refund(event)
            is SaleRecorded, is CheckoutPaid, is ReturnAccepted, is RefundIssued -> Ok(Unit)
        }.onErr { error -> _errors.tryEmit(error) }

    /**
     * The request can arrive twice, so one that already has an outcome is left alone, and the
     * refund is keyed by its reference, so the processor can't pay out twice either. Only being
     * unavailable is worth trying again. A refusal is an outcome, for sales to deal with.
     */
    private suspend fun refund(request: RefundRequested): Result<Unit, RefundServiceError> {
        val reference = request.returnId.toString()
        if (refundRepository.findByReference(reference) != null) {
            return Ok(Unit)
        }
        return paymentProcessor
            .refund(
                captureId = request.captureId,
                amount = request.amount,
                reference,
                idempotencyKey = "$reference:refund"
            )
            .mapBoth(
                success = { refund -> record(RefundSucceeded(reference, refund.id, refund.amount)) },
                failure = { error ->
                    when (error) {
                        is RefundRefused -> record(RefundRejected(reference))
                        PaymentUnavailable -> Err(PaymentRefused(error))
                        // Sales asks only for what it took through this capture
                        is CaptureNotFound, is RefundExceedsCapture, is PaymentDeclined, is InvalidPaymentMethod,
                        is AuthorizationNotFound, is AuthorizationClosed ->
                            throw IllegalStateException("Could not refund $reference: $error")
                    }
                }
            )
    }

    /** Another run may have recorded the outcome first, which leaves it recorded either way */
    private suspend fun record(outcome: PaymentsIntegrationEvent): Result<Unit, RefundServiceError> {
        val _ = refundRepository.save(outcome)
        return Ok(Unit)
    }
}
