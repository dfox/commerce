package io.dfox.commerce.infrastructure.avro

import io.dfox.commerce.domain.payments.Authorization
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.Refund

/** What the payment processor answered a [ProcessorCall], as the node that owns its account sends it back */
sealed interface ProcessorAnswer {
    data class Authorized(val authorization: Authorization) : ProcessorAnswer
    data class Captured(val capture: Capture) : ProcessorAnswer
    data class Refunded(val refund: Refund) : ProcessorAnswer
    data object Done : ProcessorAnswer
    data class Refused(val error: PaymentError) : ProcessorAnswer
}
