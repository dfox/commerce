package io.dfox.commerce.infrastructure.payments

import io.dfox.commerce.infrastructure.refundRepository
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.payments.RefundAlreadyRecorded
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.payments.published.RefundRejected
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.messaging.storeIn

class RefundRepositoryTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val payments = servers.log(TopicSpecs.payments)
    private val repository = servers.refundRepository()

    @Test
    fun testRecordsAndPublishesAnOutcomeOnlyOnce() = runBlocking {
        val outcome = RefundRejected("return-1")

        repository.save(outcome).unwrap()

        assertEquals(RefundAlreadyRecorded("return-1"), repository.save(outcome).getError())
        assertEquals(outcome, repository.findByReference("return-1"))
        assertEquals(listOf(outcome), payments.events())
    }
}
