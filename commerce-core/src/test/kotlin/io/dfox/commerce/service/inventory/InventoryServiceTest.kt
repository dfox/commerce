package io.dfox.commerce.service.inventory

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.InvalidStockQuantity
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationNotFound
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.inventory.InventoryServiceError.InventoryRefused
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class InventoryServiceTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val lamp = ProductId.random()
    private val inventory = mockk<Inventory>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val service = InventoryService(inventory, serviceLog) { at }

    private val returnId = ReturnId.random()
    // A return of 2 lamps
    private val accepted = ReturnAccepted(
        OrderId.random(),
        returnId,
        restockId = RestockId(returnId.value),
        lines = listOf(SalesLine(lamp, quantity = 2, lineTotal = Money.usd(2000).unwrap()))
    )

    // A reservation of 2 lamps that a checkout has paid for
    private val reservation = Reservation.applyRequested(
        Reservation.request(
            ReservationRequest(
                ReservationId.random(),
                holder = "cart-1",
                lines = listOf(ReservationLine(lamp, 2)),
                expiresAt = at + 10.minutes
            ),
            at
        )
    )
    private val paid = CheckoutPaid(CheckoutId.random(), reservation.id)

    @Test
    fun `takes a return back`() = runBlocking {
        coEvery { inventory.returnStock(accepted.restockId, mapOf(lamp to 2), at) } returns Ok(Unit)

        service.handle(accepted).unwrap()

        coVerifyCalled { inventory.returnStock(accepted.restockId, mapOf(lamp to 2), at) }
    }

    @Test
    fun `a return taken back already is done so hearing of it again is no error`() = runBlocking {
        coEvery { inventory.returnStock(accepted.restockId, mapOf(lamp to 2), at) } returns Err(StockAlreadyReturned(accepted.restockId))

        service.handle(accepted).unwrap()
    }

    @Test
    fun `a return that inventory refuses is an error and reported`() = runBlocking {
        coEvery { inventory.returnStock(accepted.restockId, mapOf(lamp to 2), at) } returns Err(InvalidStockQuantity(0))

        assertEquals(InventoryRefused(InvalidStockQuantity(0)), service.handle(accepted).getError())
        coVerifyCalled { serviceLog.recordError(InventoryRefused(InvalidStockQuantity(0))) }
    }

    @Test
    fun `sells what a paid checkout held`() = runBlocking {
        coEvery { inventory.commit(reservation.id, at) } returns Ok(reservation)

        service.handle(paid).unwrap()

        coVerifyCalled { inventory.commit(reservation.id, at) }
    }

    @Test
    fun `a commit that inventory refuses is an error and reported`() = runBlocking {
        coEvery { inventory.commit(reservation.id, at) } returns Err(ReservationNotFound(reservation.id))

        assertEquals(InventoryRefused(ReservationNotFound(reservation.id)), service.handle(paid).getError())
        coVerifyCalled { serviceLog.recordError(InventoryRefused(ReservationNotFound(reservation.id))) }
    }

    @Test
    fun `sales events that don't concern inventory are left alone`() = runBlocking {
        service.handle(SaleRecorded(OrderId.random(), lines = emptyList(), total = Money.usd(0).unwrap())).unwrap()

        coVerifyCalled(times = 0) { inventory.commit(any(), any()) }
        coVerifyCalled(times = 0) { inventory.returnStock(any(), any(), any()) }
    }
}
