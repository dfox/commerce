package io.dfox.commerce.service.inventory

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapError
import com.github.michaelbull.result.onErr
import com.github.michaelbull.result.recoverIf
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.inventory.InventoryServiceError.InventoryRefused
import io.dfox.commerce.service.now
import kotlin.time.Instant

/**
 * Inventory's part in what sales does: it takes returned items back, and sells the stock that a
 * paid checkout held. It reacts to sales' events, and each can arrive twice, so each is handled in
 * a way that's harmless the second time.
 *
 * @param inventory the stock and reservations it changes
 * @param serviceLog where errors are reported
 * @param clock the time, which tests set
 */
class InventoryService(
    private val inventory: Inventory,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now
) {
    /**
     * Handles one of sales' events: a return's items come back into stock, and a paid checkout's
     * stock is sold. Other events don't concern inventory.
     *
     * @param event the event
     * @return nothing if it's handled, or done already, or [InventoryServiceError.InventoryRefused]
     * if the stock refused, so the event is handled again later
     */
    suspend fun handle(event: SalesIntegrationEvent): Result<Unit, InventoryServiceError> =
        when (event) {
            is ReturnAccepted -> restock(event)
            is CheckoutPaid -> commit(event)
            is SaleRecorded, is RefundRequested, is RefundIssued -> Ok(Unit)
        }.onErr { error -> serviceLog.recordError(error) }

    /** The same restock is refused the second time, which means it already happened */
    private suspend fun restock(event: ReturnAccepted): Result<Unit, InventoryServiceError> =
        inventory
            .returnStock(
                event.restockId,
                quantities = event.lines.associate { line -> line.productId to line.quantity },
                at = clock()
            )
            .recoverIf({ error -> error is StockAlreadyReturned }) { }
            .mapError(::InventoryRefused)

    /**
     * Committing a committed reservation does nothing, so this is safe to repeat. A paid checkout's
     * reservation is pinned, which can't be released or expire, so it's still there to commit
     * however late this comes, such as from a dead letter's replay.
     */
    private suspend fun commit(event: CheckoutPaid): Result<Unit, InventoryServiceError> =
        inventory.commit(event.reservationId, clock())
            .map { }
            .mapError(::InventoryRefused)
}
