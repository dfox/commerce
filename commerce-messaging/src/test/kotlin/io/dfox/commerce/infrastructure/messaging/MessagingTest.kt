package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Ok
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.operations.deadletter.DeadLetterRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

class MessagingTest {

    private val log = mockk<EventLog<InventoryIntegrationEvent>>()
    private val consumer = mockk<EventConsumer<InventoryIntegrationEvent>>()

    init {
        every { log.name } returns "inventory"
        every { log.consumer("test") } returns consumer
    }

    @Test
    fun `settling leaves a backlog that stays the same, such as a record waiting to be tried again`() = runBlocking {
        coEvery { consumer.poll(any(), any()) } returns emptyList()
        coEvery { consumer.progress() } returns ConsumerProgress(backlog = 1, lastError = null, partitions = emptyList())
        val subscription = Subscription("test", log, serviceLog = mockk(relaxed = true)) { Ok(Unit) }

        val waited = measureTime { Messaging(listOf(subscription), mockk<DeadLetterRepository>()).runUntilSettled() }

        // It waits for the backlog to move, for longer than a record takes to reach a reader, before leaving it
        assertTrue(waited >= 150.milliseconds, waited.toString())
    }
}
