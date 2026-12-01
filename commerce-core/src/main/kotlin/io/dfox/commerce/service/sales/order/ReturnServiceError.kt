package io.dfox.commerce.service.sales.order

import io.dfox.commerce.domain.sales.order.OrderError
import io.dfox.commerce.service.ServiceError

/**
 * What the return service can't do. Only the order refusing a return reaches the admin. A step
 * that can't be recorded now, such as after a version conflict, is handled again later.
 */
sealed interface ReturnServiceError : ServiceError {
    /**
     * The order refused the return or a step of it, or wasn't found, as the domain reports it.
     *
     * @property error why
     */
    data class OrderRefused(val error: OrderError): ReturnServiceError
}
