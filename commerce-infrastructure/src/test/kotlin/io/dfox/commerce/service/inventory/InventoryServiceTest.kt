package io.dfox.commerce.service.inventory

import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.infrastructure.inventory.testInventory
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import io.dfox.commerce.service.RecordingServiceLog
import kotlin.time.Instant
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.storeIn
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.inventory.EventSourcedRestockRepository

class InventoryServiceTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val lamp = ProductId.random()
    private val inventoryLog = servers.log(TopicSpecs.inventory)
    private val repository = servers.testInventory(restocks = EventSourcedRestockRepository(storeIn(inventoryLog), servers.store))
    private val service = InventoryService(repository, RecordingServiceLog()) { at }

    private fun accepted(quantity: Int): ReturnAccepted {
        val returnId = ReturnId.random()
        return ReturnAccepted(
            OrderId.random(),
            returnId,
            restockId = RestockId(returnId.value),
            lines = listOf(SalesLine(lamp, quantity, lineTotal = Money.usd(1000L * quantity).unwrap()))
        )
    }

    @Test
    fun testTakesAReturnBackOnceHoweverOftenItHearsOfIt() = runBlocking {
        val accepted = accepted(2)

        service.handle(accepted).unwrap()
        service.handle(accepted).unwrap()

        assertEquals(2, repository.findItem(lamp)?.onHand)
        assertEquals(listOf(StockRestocked(accepted.restockId)), inventoryLog.events())
    }

    @Test
    fun testSellsWhatAPaidCheckoutHeldOnceHoweverOftenItHearsOfIt() = runBlocking {
        repository.receive(lamp, 5, at).unwrap()
        val reservation = ReservationRequest(
            ReservationId.random(),
            holder = "cart-1",
            lines = listOf(ReservationLine(lamp, 2)),
            expiresAt = at + 10.minutes
        )
        val _ = repository.reserve(reservation, at).unwrap()
        val _ = repository.pin(reservation.id, at).unwrap()
        val paid = CheckoutPaid(CheckoutId.random(), reservation.id)

        service.handle(paid).unwrap()
        service.handle(paid).unwrap()

        assertEquals(ReservationStatus.Committed, repository.findReservation(reservation.id)?.status)
        assertEquals(3, repository.findItem(lamp)?.onHand)
    }
}
