package io.dfox.commerce.infrastructure

import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class InMemoryOutboxTest {

    private val outbox = InMemoryOutbox<InventoryIntegrationEvent>("inventory")

    private fun restocked() = StockRestocked(RestockId.random())

    @Test
    fun testGivesEventsAfterAPositionInOrder() = runBlocking {
        val events = List(3) { restocked() }
        events.forEach { outbox.append(it) }

        assertEquals(events, outbox.readAfter(0, 10).map { it.event })
        assertEquals(listOf(2L, 3L), outbox.readAfter(1, 10).map { it.position })
        assertEquals(listOf(2L), outbox.readAfter(1, 1).map { it.position })
        assertEquals(emptyList(), outbox.readAfter(3, 10))
    }

    @Test
    fun testItsHeadIsTheLatestPosition() {
        assertEquals(0, outbox.head.value)

        outbox.append(restocked())
        outbox.append(restocked())

        assertEquals(2, outbox.head.value)
    }
}
