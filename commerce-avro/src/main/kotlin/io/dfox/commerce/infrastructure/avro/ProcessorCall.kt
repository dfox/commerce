package io.dfox.commerce.infrastructure.avro

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.PaymentMethod

/** A call that changes the payment processor's records, as one node sends it to the node that owns what it's about */
sealed interface ProcessorCall {
    data class Authorize(val amount: Money, val method: PaymentMethod, val reference: String, val idempotencyKey: String) : ProcessorCall
    data class Capture(val authorizationId: String, val idempotencyKey: String) : ProcessorCall
    data class Void(val authorizationId: String, val idempotencyKey: String) : ProcessorCall
    data class Refund(val captureId: String, val amount: Money, val reference: String, val idempotencyKey: String) : ProcessorCall
}
