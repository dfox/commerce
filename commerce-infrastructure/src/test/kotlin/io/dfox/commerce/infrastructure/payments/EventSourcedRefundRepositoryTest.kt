package io.dfox.commerce.infrastructure.payments

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.payments.RefundAlreadyRecorded
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.payments.published.RefundRejected
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.messaging.storeIn

class EventSourcedRefundRepositoryTest {

    private val payments = InMemoryEventLog(TopicSpecs.payments)
    private val repository = EventSourcedRefundRepository(storeIn(payments))

    @Test
    fun testRecordsAndPublishesAnOutcomeOnlyOnce() = runBlocking {
        val outcome = RefundRejected("return-1")

        repository.save(outcome).unwrap()

        assertEquals(RefundAlreadyRecorded("return-1"), repository.save(outcome).getError())
        assertEquals(outcome, repository.findByReference("return-1"))
        assertEquals(listOf(outcome), payments.events())
    }
}
