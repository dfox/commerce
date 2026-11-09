package io.dfox.commerce.infrastructure.payments

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.payments.RefundAlreadyRecorded
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.payments.published.RefundRejected
import io.dfox.commerce.infrastructure.messaging.InMemoryOutbox
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class InMemoryRefundRepositoryTest {

    private val outbox = InMemoryOutbox<PaymentsIntegrationEvent>("payments")
    private val repository = InMemoryRefundRepository(outbox)

    @Test
    fun testRecordsAndPublishesAnOutcomeOnlyOnce() = runBlocking {
        val outcome = RefundRejected("return-1")

        repository.save(outcome).unwrap()

        assertEquals(RefundAlreadyRecorded("return-1"), repository.save(outcome).getError())
        assertEquals(outcome, repository.findByReference("return-1"))
        assertEquals(listOf(outcome), outbox.findPending().map { it.event })
    }
}
