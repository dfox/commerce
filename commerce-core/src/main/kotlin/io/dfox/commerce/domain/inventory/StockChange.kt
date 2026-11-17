package io.dfox.commerce.domain.inventory

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import kotlin.time.Instant

/**
 * A change to one product's stock, as data rather than a function, so that it can be sent to the
 * node that owns the product and handled there, under the product's lock. Each kind is one of
 * [InventoryItem]'s commands, made at [at].
 */
sealed interface StockChange {
    val at: Instant

    /** What the change makes of [item]: its event, nothing if it's done already, or why it can't happen */
    fun decide(item: InventoryItem): Result<InventoryEvent?, InventoryError>

    data class Receive(val quantity: Int, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = item.receive(quantity, at)
    }

    data class ReceiveFirst(val quantity: Int, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = item.receiveFirst(quantity, at)
    }

    data class Remove(val quantity: Int, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = item.remove(quantity, at)
    }

    data class Return(val quantity: Int, val restockId: RestockId, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = item.returnStock(quantity, restockId, at)
    }

    data class Hold(
        val reservationId: ReservationId,
        val quantity: Int,
        val expiresAt: Instant,
        override val at: Instant
    ) : StockChange {
        override fun decide(item: InventoryItem) = item.hold(reservationId, quantity, expiresAt, at)
    }

    data class Pin(val reservationId: ReservationId, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = item.pin(reservationId, at)
    }

    data class Unpin(val reservationId: ReservationId, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = Ok(item.unpin(reservationId, at))
    }

    data class Commit(val reservationId: ReservationId, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = Ok(item.commit(reservationId, at))
    }

    data class Release(val reservationId: ReservationId, val reason: ReleaseReason, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = Ok(item.release(reservationId, reason, at))
    }
}
