package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.service.RelayStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.toList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class OutboxRelayTest {

    private val outbox = InMemoryOutbox<InventoryIntegrationEvent>("inventory")
    private val log = InMemoryEventLog(TopicSpecs.inventory)
    private val relay = OutboxRelay(outbox, log)

    private fun restocked() = StockRestocked(RestockId.random())

    @Test
    fun testSendsWhatsWaitingToTheLogUnderEachEventsKeyAndEmptiesTheOutbox() = runBlocking {
        val events = List(2) { restocked() }
        events.forEach { outbox.append(it) }

        assertEquals(RelayStatus(source = "inventory", pending = 2), relay.status())
        assertEquals(2, relay.runOnce())

        val records = log.readAll().toList()
        assertEquals(events.map { it.key }.toSet(), records.map { it.key }.toSet())
        assertEquals(events.toSet(), records.map { it.event.unwrap() }.toSet())
        assertEquals(0, relay.status().pending)
    }

    @Test
    fun testSendsEachEventOnce() = runBlocking {
        outbox.append(restocked())

        val _ = relay.runOnce()
        assertEquals(0, relay.runOnce())

        assertEquals(1, log.readAll().toList().size)
    }

    @Test
    fun testWhenRunningItSendsEventsAsTheyArrive() = runBlocking {
        val job = relay.launchIn(this)

        outbox.append(restocked())

        withTimeout(5.seconds) {
            while (log.readAll().toList().isEmpty()) {
                delay(5)
            }
        }
        job.cancel()
    }
}
