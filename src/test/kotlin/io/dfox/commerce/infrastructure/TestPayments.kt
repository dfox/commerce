package io.dfox.commerce.infrastructure

import io.dfox.commerce.domain.PaymentMethod

/** A card that the fake processor always accepts */
val succeedingCard = PaymentMethod(FakePaymentProcessor.SUCCEEDS)
