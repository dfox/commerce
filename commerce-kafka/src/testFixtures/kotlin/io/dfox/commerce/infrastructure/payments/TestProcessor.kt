package io.dfox.commerce.infrastructure.payments

import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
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

/** Every webhook sent here, in the order the processor sent them, if its log has one partition */
suspend fun EventLog<PaymentEvent>.sent(): List<PaymentEvent> = events()
