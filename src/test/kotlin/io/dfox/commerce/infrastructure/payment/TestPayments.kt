package io.dfox.commerce.infrastructure.payment

import io.dfox.commerce.domain.payment.PaymentMethod

/** A card that the fake processor always accepts */
val succeedingCard = PaymentMethod(FakePaymentProcessor.SUCCEEDS)
