package io.dfox.commerce.infrastructure.payments

import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import kotlin.uuid.Uuid

/** A card that the fake processor always accepts */
val succeedingCard = PaymentMethod(FakePaymentProcessor.SUCCEEDS)

/** A card that pays, but whose issuer refuses every refund */
val refundFailingCard = PaymentMethod(FakePaymentProcessor.REFUND_FAILS)

/** Takes [amount] with [method], as a completed checkout does, and returns the capture to refund */
suspend fun FakePaymentProcessor.paid(amount: Money, method: PaymentMethod = succeedingCard): Capture {
    val key = Uuid.random().toString()
    return authorize(amount, method, reference = key, idempotencyKey = "$key:authorize")
        .andThen { authorization -> capture(authorization.id, "$key:capture") }
        .unwrap()
}

/** Where a test's processor sends its webhooks, which are also its records */
fun webhooks() = InMemoryEventLog(TopicSpecs.paymentWebhooks)

/**
 * Every webhook sent here, in the order the processor sent them. The topic only keeps a payment's
 * own in order, so they're put back in the processor's order.
 */
suspend fun EventLog<PaymentEvent>.sent(): List<PaymentEvent> = events().sortedBy { it.sequenceNumber }
