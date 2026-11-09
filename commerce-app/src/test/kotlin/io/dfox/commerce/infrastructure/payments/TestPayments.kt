package io.dfox.commerce.infrastructure.payments

import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.PaymentMethod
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
