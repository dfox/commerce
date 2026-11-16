package io.dfox.commerce.infrastructure.payments

import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import io.dfox.commerce.domain.payments.PaymentProcessor
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import kotlin.uuid.Uuid

/** A card that the fake processor always accepts */
val succeedingCard = PaymentMethod(FakeProcessorRules.SUCCEEDS)

/** A card that pays, but whose issuer refuses every refund */
val refundFailingCard = PaymentMethod(FakeProcessorRules.REFUND_FAILS)

/** Takes [amount] with [method], as a completed checkout does, and returns the capture to refund */
suspend fun PaymentProcessor.paid(amount: Money, method: PaymentMethod = succeedingCard): Capture {
    val key = Uuid.random().toString()
    return authorize(amount, method, reference = key, idempotencyKey = "$key:authorize")
        .andThen { authorization -> capture(authorization.id, "$key:capture") }
        .unwrap()
}

/**
 * Where a test's processor sends its webhooks, which are also its records. With one partition, as
 * a test that reads them back makes its servers, they're read back in the order the processor sent them.
 */
fun TestServers.webhooks() = log(TopicSpecs.paymentWebhooks)

/** Every webhook sent here, in the order the processor sent them, if it has one partition, as [webhooks] does */
suspend fun EventLog<PaymentEvent>.sent(): List<PaymentEvent> = events()
