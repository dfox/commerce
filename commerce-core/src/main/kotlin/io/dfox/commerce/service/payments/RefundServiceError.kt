package io.dfox.commerce.service.payments

import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.service.ServiceError

/** What the refund service can't do now, so the event that asked for it is handled again later */
sealed interface RefundServiceError : ServiceError {
    /**
     * The processor couldn't make the refund now, such as when it's unavailable.
     *
     * @property error why
     */
    data class PaymentRefused(val error: PaymentError): RefundServiceError
}
