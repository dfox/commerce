package io.dfox.commerce.domain.inventory.published

import io.dfox.commerce.domain.IntegrationEvent

/** What inventory tells the other contexts */
sealed interface InventoryIntegrationEvent : IntegrationEvent

/**
 * Stock taken back into inventory is back on hand, once, however many products it had.
 *
 * @property restockId the stock's name, which the return that sent it back chose
 */
data class StockRestocked(val restockId: RestockId): InventoryIntegrationEvent {
    override val key: String
        get() = restockId.toString()
}
