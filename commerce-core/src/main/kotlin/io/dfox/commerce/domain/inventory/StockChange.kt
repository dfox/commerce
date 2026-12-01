package io.dfox.commerce.domain.inventory

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import kotlin.time.Instant

/**
 * A change to one product's stock, as data rather than a function, so that it can be sent to
 * whichever node handles the product's changes, one at a time. Each kind is one of
 * [InventoryItem]'s commands.
 */
sealed interface StockChange {
    /** When it was asked for */
    val at: Instant

    /**
     * Runs the change's command on a product's stock.
     *
     * @param item the stock as it is now
     * @return the change's event, or null if it's done already, or the [InventoryError] saying why
     * it can't happen
     */
    fun decide(item: InventoryItem): Result<InventoryEvent?, InventoryError>

    /**
     * Receives stock, as [InventoryItem.receive] does
     *
     * @property quantity how many arrived
     */
    data class Receive(val quantity: Int, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = item.receive(quantity, at)
    }

    /**
     * Receives a product's first stock, as [InventoryItem.receiveFirst] does
     *
     * @property quantity how many arrived
     */
    data class ReceiveFirst(val quantity: Int, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = item.receiveFirst(quantity, at)
    }

    /**
     * Removes stock, as [InventoryItem.remove] does
     *
     * @property quantity how many left
     */
    data class Remove(val quantity: Int, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = item.remove(quantity, at)
    }

    /**
     * Takes stock back, as [InventoryItem.returnStock] does
     *
     * @property quantity how many came back
     * @property restockId the name they came back under
     */
    data class Return(val quantity: Int, val restockId: RestockId, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = item.returnStock(quantity, restockId, at)
    }

    /**
     * Holds stock for a reservation, as [InventoryItem.hold] does
     *
     * @property reservationId the reservation
     * @property quantity how many to hold
     * @property expiresAt when the hold runs out
     */
    data class Hold(
        val reservationId: ReservationId,
        val quantity: Int,
        val expiresAt: Instant,
        override val at: Instant
    ) : StockChange {
        override fun decide(item: InventoryItem) = item.hold(reservationId, quantity, expiresAt, at)
    }

    /**
     * Pins a reservation's hold, as [InventoryItem.pin] does
     *
     * @property reservationId the reservation
     */
    data class Pin(val reservationId: ReservationId, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = item.pin(reservationId, at)
    }

    /**
     * Unpins a reservation's hold, as [InventoryItem.unpin] does
     *
     * @property reservationId the reservation
     */
    data class Unpin(val reservationId: ReservationId, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = Ok(item.unpin(reservationId, at))
    }

    /**
     * Sells a reservation's hold, as [InventoryItem.commit] does
     *
     * @property reservationId the reservation
     */
    data class Commit(val reservationId: ReservationId, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = Ok(item.commit(reservationId, at))
    }

    /**
     * Gives back a reservation's hold, as [InventoryItem.release] does
     *
     * @property reservationId the reservation
     * @property reason why it's let go
     */
    data class Release(val reservationId: ReservationId, val reason: ReleaseReason, override val at: Instant) : StockChange {
        override fun decide(item: InventoryItem) = Ok(item.release(reservationId, reason, at))
    }
}
