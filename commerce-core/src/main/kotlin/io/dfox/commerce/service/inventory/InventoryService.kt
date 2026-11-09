package io.dfox.commerce.service.inventory

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapError
import com.github.michaelbull.result.onErr
import com.github.michaelbull.result.recoverIf
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.service.eventFlow
import io.dfox.commerce.service.inventory.InventoryServiceError.InventoryRefused
import io.dfox.commerce.service.now
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.time.Instant

/**
 * Inventory's part in what sales does: it takes returned items back, and sells the stock that a
 * paid checkout held. It reacts to sales' events, and each can arrive twice, so each is handled in
 * a way that's harmless the second time.
 */
class InventoryService(
    private val inventoryRepository: InventoryRepository,
    private val clock: () -> Instant = ::now
) {
    private val _errors = eventFlow<InventoryServiceError>()

    val errors: SharedFlow<InventoryServiceError> = _errors.asSharedFlow()

    suspend fun handle(event: SalesIntegrationEvent): Result<Unit, InventoryServiceError> =
        when (event) {
            is ReturnAccepted -> restock(event)
            is CheckoutPaid -> commit(event)
            is SaleRecorded, is RefundRequested, is RefundIssued -> Ok(Unit)
        }.onErr { error -> _errors.tryEmit(error) }

    /** The same restock is refused the second time, which means it already happened */
    private suspend fun restock(event: ReturnAccepted): Result<Unit, InventoryServiceError> =
        inventoryRepository
            .returnStock(
                event.restockId,
                quantities = event.lines.associate { line -> line.productId to line.quantity },
                at = clock()
            )
            .recoverIf({ error -> error is StockAlreadyReturned }) { }
            .mapError(::InventoryRefused)

    /** Committing a committed reservation does nothing, so this is safe to repeat */
    private suspend fun commit(event: CheckoutPaid): Result<Unit, InventoryServiceError> =
        inventoryRepository.commit(event.reservationId, clock())
            .map { }
            .mapError(::InventoryRefused)
}
