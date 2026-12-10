package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.coVerifyCalled
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import kotlin.test.assertFailsWith
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** What a service reports, as it reaches the operations topic */
class TopicServiceLogTest {

    private val operations = mockk<EventLog<OperationRecord>>()
    private val serviceLog = TopicServiceLog("cart", operations)

    private data object CartRefused : ServiceError

    private data class CartsExpired(override val createdAt: Instant, val expired: Int) : ServiceEvent

    /** An error whose property throws when it's read, as one Jackson can't write does */
    private class Unwritable : ServiceError {
        @Suppress("unused")
        val value: String get() = throw IllegalStateException("Can't be read")
    }

    @Test
    fun `an error or an event is published under its type and its source`() = runBlocking {
        val published = mutableListOf<OperationRecord>()
        coEvery { operations.publish(capture(published)) } returns mockk()

        serviceLog.recordError(CartRefused)
        serviceLog.recordEvent(CartsExpired(Instant.parse("2026-01-01T12:00:00Z"), expired = 2))

        assertEquals(listOf("CartRefused", "CartsExpired"), published.map { it.type })
        assertEquals(listOf("cart", "cart"), published.map { it.source })
    }

    @Test
    fun `a topic that can't take a message does not fail what reported it`() = runBlocking {
        every { operations.name } returns "operations"
        val record = slot<OperationRecord>()
        coEvery { operations.publish(capture(record)) } throws IllegalStateException("The broker is down")

        serviceLog.recordError(CartRefused)

        assertEquals("CartRefused", record.captured.type)
    }

    @Test
    fun `a message that can't be written as JSON does not fail what reported it`() = runBlocking {
        every { operations.name } returns "operations"

        serviceLog.recordError(Unwritable())

        coVerifyCalled(times = 0) { operations.publish(any()) }
    }

    @Test
    fun `cancellation while publishing gets through`() = runBlocking {
        coEvery { operations.publish(any()) } throws CancellationException("Stopped")

        val _ = assertFailsWith<CancellationException> { serviceLog.recordError(CartRefused) }
    }
}
