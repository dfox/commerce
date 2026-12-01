package io.dfox.commerce.infrastructure.avro

import io.dfox.commerce.domain.payments.Authorization
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.Refund

/** What the payment processor answered a [ProcessorCall], as the node that owns its account sends it back */
sealed interface ProcessorAnswer {
    /**
     * The amount is held.
     *
     * @property authorization what holds it
     */
    data class Authorized(val authorization: Authorization) : ProcessorAnswer

    /**
     * The amount was taken.
     *
     * @property capture what took it
     */
    data class Captured(val capture: Capture) : ProcessorAnswer

    /**
     * The amount was given back.
     *
     * @property refund what gave it back
     */
    data class Refunded(val refund: Refund) : ProcessorAnswer

    /** The call was made, and has nothing to say back, as for a void */
    data object Done : ProcessorAnswer

    /**
     * The processor refused the call.
     *
     * @property error why
     */
    data class Refused(val error: PaymentError) : ProcessorAnswer
}
