package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import kotlin.test.Test
import kotlin.test.assertEquals

class InMemoryOutboxTest {

    private val outbox = InMemoryOutbox<InventoryIntegrationEvent>("inventory")

    private fun restocked() = StockRestocked(RestockId.random())

    @Test
    fun testKeepsEventsInOrderUntilEachIsSent() {
        val events = List(3) { restocked() }
        events.forEach { outbox.append(it) }

        assertEquals(events, outbox.findPending().map { it.event })
        assertEquals(3, outbox.pending.value)

        outbox.markSent(outbox.findPending().first().id)

        assertEquals(events.drop(1), outbox.findPending().map { it.event })
        assertEquals(2, outbox.pending.value)
    }

    @Test
    fun testMarkingAnythingButTheOldestAsSentChangesNothing() {
        outbox.append(restocked())
        outbox.append(restocked())

        outbox.markSent(outbox.findPending().last().id)

        assertEquals(2, outbox.pending.value)
    }
}
