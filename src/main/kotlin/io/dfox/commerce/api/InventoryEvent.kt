package io.dfox.commerce.api

import io.dfox.commerce.domain.StockCommitted
import io.dfox.commerce.domain.StockReceived
import io.dfox.commerce.domain.StockReleased
import io.dfox.commerce.domain.StockRemoved
import io.dfox.commerce.domain.StockReserved
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.InventoryEvent as DomainInventoryEvent

data class InventoryEvent(
    val type: String,
    val productId: Uuid,
    val sequenceNumber: Int,
    val createdAt: Instant,
    val quantity: Int,
    val reservationId: Uuid? = null,
    val reason: String? = null
)

fun DomainInventoryEvent.toApi(): InventoryEvent =
    when (this) {
        is StockReceived ->
            InventoryEvent("StockReceived", productId, sequenceNumber, createdAt, quantity)
        is StockRemoved ->
            InventoryEvent("StockRemoved", productId, sequenceNumber, createdAt, quantity)
        is StockReserved ->
            InventoryEvent("StockReserved", productId, sequenceNumber, createdAt, quantity, reservationId)
        is StockReleased ->
            InventoryEvent("StockReleased", productId, sequenceNumber, createdAt, quantity, reservationId, reason.name)
        is StockCommitted ->
            InventoryEvent("StockCommitted", productId, sequenceNumber, createdAt, quantity, reservationId)
    }
