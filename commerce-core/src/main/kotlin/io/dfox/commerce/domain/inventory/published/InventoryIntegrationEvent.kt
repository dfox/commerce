package io.dfox.commerce.domain.inventory.published

import io.dfox.commerce.domain.IntegrationEvent

/** What inventory tells the other contexts */
sealed interface InventoryIntegrationEvent : IntegrationEvent

/** The stock named [restockId] is back on hand, once, however many products it had */
data class StockRestocked(val restockId: RestockId): InventoryIntegrationEvent {
    override val key: String
        get() = restockId.toString()
}
