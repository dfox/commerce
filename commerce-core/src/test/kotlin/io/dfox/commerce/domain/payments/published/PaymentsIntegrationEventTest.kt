package io.dfox.commerce.domain.payments.published

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import kotlin.test.Test
import kotlin.test.assertEquals

class PaymentsIntegrationEventTest {

    @Test
    fun `a refund's outcome is keyed by its reference, so the outcomes of one refund stay in order`() {
        assertEquals("return-1", RefundSucceeded("return-1", refundId = "re_1", Money.usd(1000).unwrap()).key)
        assertEquals("return-1", RefundRejected("return-1").key)
    }
}
