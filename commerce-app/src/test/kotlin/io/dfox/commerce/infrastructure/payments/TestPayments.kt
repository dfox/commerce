package io.dfox.commerce.infrastructure.payments

import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.infrastructure.messaging.InMemoryOutbox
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

/** Where a test's processor queues its webhooks */
fun webhooks() = InMemoryOutbox<PaymentEvent>("payment-webhooks")

/** Every webhook queued here, in order */
fun InMemoryOutbox<PaymentEvent>.sent(): List<PaymentEvent> = findPending().map { it.event }
