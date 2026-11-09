package io.dfox.commerce.service.sales.order

import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.sales.order.OrderError
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure
import kotlin.time.Instant

/**
 * What the return service can't do. What the order, the stock or the processor refused is passed
 * on as it was. A refusal by the stock or the processor only stops a return part way, and it's
 * picked up again later.
 */
sealed interface ReturnServiceError : ServiceError {
    /** The order refused the return or a step of it, or wasn't found, as the domain reports it */
    data class OrderRefused(val error: OrderError): ReturnServiceError

    /** The stock couldn't take the return's items back */
    data class InventoryRefused(val error: InventoryError): ReturnServiceError

    /** The processor couldn't make the refund now, such as when it's unavailable */
    data class PaymentRefused(val error: PaymentError): ReturnServiceError

    data class ReturnsResumeFailed(
        override val createdAt: Instant,
        override val cause: Exception
    ): ServiceFailure, ReturnServiceError
}
