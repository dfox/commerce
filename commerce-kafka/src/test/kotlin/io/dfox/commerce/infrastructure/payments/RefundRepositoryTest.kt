package io.dfox.commerce.infrastructure.payments

import io.dfox.commerce.infrastructure.messaging.kafka.payments.StreamsRefundRepository
import io.dfox.commerce.infrastructure.messaging.kafka.TestLogs
import kotlin.test.AfterTest
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.payments.RefundAlreadyRecorded
import io.dfox.commerce.domain.payments.published.RefundRejected
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events

class RefundRepositoryTest {

    private val logs = TestLogs()
    private val aggregates = logs.aggregates()

    @AfterTest
    fun closeLogs() = logs.close()

    private val payments = logs.log(TopicSpecs.payments)
    private val repository = StreamsRefundRepository(aggregates)

    @Test
    fun `records and publishes an outcome only once`() = runBlocking {
        val outcome = RefundRejected("return-1")

        repository.save(outcome).unwrap()

        assertEquals(RefundAlreadyRecorded("return-1"), repository.save(outcome).getError())
        assertEquals(outcome, repository.findByReference("return-1"))
        assertEquals(listOf(outcome), payments.events())
    }
}
