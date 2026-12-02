package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.published.ProductId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import kotlin.time.Instant

/**
 * A product's stock at a moment in time, with holds that have run out counted as available.
 *
 * @property onHand how many the shop has
 * @property reserved how many of them are held for reservations
 */
data class StockLevel(val onHand: Int, val reserved: Int) {
    /** How many can still be held or removed */
    val available: Int
        get() = onHand - reserved
}

/**
 * Stock held for one reservation.
 *
 * @property quantity how many
 * @property expiresAt when it runs out, unless it's pinned
 * @property pinned whether its holder is buying it, which stops it running out
 */
data class Hold(val quantity: Int, val expiresAt: Instant, val pinned: Boolean = false) {
    init {
        if (quantity < 1) {
            throw IllegalArgumentException("Invalid quantity: $quantity")
        }
    }

    /**
     * Says whether it still holds its stock, rather than having run out.
     *
     * @param at the time to judge it by
     * @return true if it's pinned, or [at] is before [expiresAt]
     */
    fun isLiveAt(at: Instant): Boolean = pinned || at < expiresAt
}

/**
 * The stock of one product: how many the shop has, and how many are held for checkouts. Which
 * restocks it has taken back isn't kept here, since that grows with every return: its repository
 * refuses the same restock twice, as it would a duplicate.
 *
 * Expiry is logical first: a hold that has run out stops counting against what's available at
 * once, and stays among [holds] only until something releases it. It can't be pinned or bought,
 * so its stock is free for another hold or to be removed.
 *
 * @property productId the product
 * @property version the sequence number of its latest event, or 0 if it has none
 * @property onHand how many the shop has, including those held
 * @property holds its stock held for reservations, by reservation
 * @property updatedAt the latest time any of its events happened, or null if it has none
 */
@ConsistentCopyVisibility
data class InventoryItem private constructor(
    val productId: ProductId,
    val version: Int,
    val onHand: Int,
    val holds: Map<ReservationId, Hold> = emptyMap(),
    val updatedAt: Instant? = null
) {
    /** Everything held, including holds that have run out but haven't been released */
    val reserved: Int
        get() = holds.values.sumOf { it.quantity }

    init {
        if (onHand < 0) {
            throw IllegalArgumentException("Invalid stock: On hand: $onHand")
        }
    }

    /** Makes items, new or from what a store kept */
    companion object {
        /**
         * Makes the stock of a product that has never had any.
         *
         * @param productId the product
         * @return its stock, with none on hand
         */
        fun create(productId: ProductId): InventoryItem = InventoryItem(productId, 0, 0)

        /**
         * Rebuilds stock that a store kept, from the properties of what it saved. Only stores may
         * call this (enforced by SourceRulesTest), since everything else changes stock through its
         * events.
         *
         * @param productId the product
         * @param version the sequence number of its latest event
         * @param onHand how many the shop has
         * @param holds its holds, by reservation
         * @param updatedAt the latest time any of its events happened
         * @return the stock
         * @throws IllegalArgumentException if [version] or [onHand] is negative, which only
         * corrupted state could cause
         */
        fun restore(
            productId: ProductId,
            version: Int,
            onHand: Int,
            holds: Map<ReservationId, Hold>,
            updatedAt: Instant?
        ): InventoryItem {
            if (version < 0) {
                throw IllegalArgumentException("Invalid version: $version")
            }
            return InventoryItem(productId, version, onHand, holds, updatedAt)
        }
    }

    /**
     * Counts what's held, leaving out holds that have run out.
     *
     * @param at the time to judge the holds by
     * @return how many are held at [at]
     */
    fun reservedAt(at: Instant): Int = holds.values.filter { it.isLiveAt(at) }.sumOf { it.quantity }

    /**
     * Counts what can still be held or removed.
     *
     * @param at the time to judge the holds by
     * @return how many are on hand and not held at [at]
     */
    fun availableAt(at: Instant): Int = onHand - reservedAt(at)

    /**
     * Finds the stock's level.
     *
     * @param at the time to judge the holds by
     * @return what's on hand and held at [at]
     */
    fun stockAt(at: Instant): StockLevel = StockLevel(onHand, reservedAt(at))

    /**
     * Adds stock that arrived, such as a delivery.
     *
     * @param quantity how many
     * @param at when it arrived
     * @return [StockReceived], or [InvalidStockQuantity] or [StockLimitExceeded]
     */
    fun receive(quantity: Int, at: Instant): Result<StockReceived, InventoryError> =
        if (quantity < 1) {
            Err(InvalidStockQuantity(quantity))
        }
        else if (quantity > Int.MAX_VALUE - onHand) {
            Err(StockLimitExceeded(productId, onHand, quantity))
        }
        else {
            Ok(StockReceived(
                productId,
                sequenceNumber = version + 1,
                createdAt = at,
                quantity
            ))
        }

    /**
     * Receives a product's first stock, if it has never had any. A seed can then be run again, or
     * by two nodes at once, without the stock being received twice, since the product's changes
     * are handled one at a time.
     *
     * @param quantity how many
     * @param at when it arrived
     * @return [StockReceived], or null if the product has had stock before, or
     * [InvalidStockQuantity] or [StockLimitExceeded]
     */
    fun receiveFirst(quantity: Int, at: Instant): Result<StockReceived?, InventoryError> =
        if (version > 0) Ok(null) else receive(quantity, at)

    /**
     * Takes back stock, such as items a customer returned. Saving it is refused if the product took
     * back the same restock already, so a step that's repeated after a failure can't add it twice.
     *
     * @param quantity how many
     * @param restockId the name the stock comes back under
     * @param at when it came back
     * @return [StockReturned], or [InvalidStockQuantity] or [StockLimitExceeded]
     */
    fun returnStock(quantity: Int, restockId: RestockId, at: Instant): Result<StockReturned, InventoryError> =
        if (quantity < 1) {
            Err(InvalidStockQuantity(quantity))
        }
        else if (quantity > Int.MAX_VALUE - onHand) {
            Err(StockLimitExceeded(productId, onHand, quantity))
        }
        else {
            Ok(StockReturned(
                productId,
                sequenceNumber = version + 1,
                createdAt = at,
                quantity,
                restockId
            ))
        }

    /**
     * Takes away stock that left without being sold, such as after a count. Only stock that isn't
     * held can be removed, so a checkout can always get what it holds.
     *
     * @param quantity how many
     * @param at when it left
     * @return [StockRemoved], or [InvalidStockQuantity] or [InsufficientStock]
     */
    fun remove(quantity: Int, at: Instant): Result<StockRemoved, InventoryError> =
        if (quantity < 1) {
            Err(InvalidStockQuantity(quantity))
        }
        else if (quantity > availableAt(at)) {
            Err(InsufficientStock(listOf(StockShortage(productId, quantity, availableAt(at)))))
        }
        else {
            Ok(StockRemoved(
                productId,
                sequenceNumber = version + 1,
                createdAt = at,
                quantity
            ))
        }

    /**
     * Holds stock for a reservation until a time. Holding for the same reservation again does
     * nothing, so a step that's repeated can't hold twice.
     *
     * @param reservationId the reservation
     * @param quantity how many
     * @param expiresAt when the hold runs out
     * @param at when it was asked for
     * @return [StockReserved], or null if the reservation holds stock already, or
     * [InvalidStockQuantity] or [InsufficientStock]
     */
    fun hold(
        reservationId: ReservationId,
        quantity: Int,
        expiresAt: Instant,
        at: Instant
    ): Result<StockReserved?, InventoryError> =
        if (reservationId in holds) {
            Ok(null)
        }
        else if (quantity < 1) {
            Err(InvalidStockQuantity(quantity))
        }
        else if (quantity > availableAt(at)) {
            Err(InsufficientStock(listOf(StockShortage(productId, quantity, availableAt(at)))))
        }
        else {
            Ok(StockReserved(
                productId,
                sequenceNumber = version + 1,
                createdAt = at,
                quantity,
                reservationId,
                expiresAt
            ))
        }

    /**
     * Stops a reservation's hold running out, while it's bought. A hold that has run out, or that's
     * gone, can't be bought any more.
     *
     * A hold that had run out by [updatedAt] is refused too, even if [at] is earlier. [at] is read
     * before the request reaches the item, and in between another hold may have been given the
     * stock this one let go, so pinning it then would sell that stock twice.
     *
     * @param reservationId the reservation
     * @param at when it was asked for
     * @return [StockPinned], or null if the hold is pinned already, or [ReservationClosed] if the
     * hold has run out or is gone
     */
    fun pin(reservationId: ReservationId, at: Instant): Result<StockPinned?, InventoryError> {
        val hold = holds[reservationId]
        return if (hold == null || !hold.isLiveAt(latest(at))) {
            Err(ReservationClosed(ReservationStatus.Released(ReleaseReason.EXPIRED)))
        }
        else if (hold.pinned) {
            Ok(null)
        }
        else {
            Ok(StockPinned(productId, sequenceNumber = version + 1, createdAt = at, hold.quantity, reservationId))
        }
    }

    /**
     * Lets a reservation's hold run out again, such as after a payment that didn't go through.
     *
     * @param reservationId the reservation
     * @param at when it was asked for
     * @return [StockUnpinned], or null if the hold isn't pinned
     */
    fun unpin(reservationId: ReservationId, at: Instant): StockUnpinned? =
        holds[reservationId]
            ?.takeIf { it.pinned }
            ?.let { hold -> StockUnpinned(productId, sequenceNumber = version + 1, createdAt = at, hold.quantity, reservationId) }

    /**
     * Sells a reservation's pinned hold.
     *
     * @param reservationId the reservation
     * @param at when it was sold
     * @return [StockCommitted], or null if there's no hold, which means it has already been sold,
     * since a pinned hold can't be released or run out
     * @throws IllegalStateException if the hold isn't pinned, which indicates a bug, because it
     * must be pinned while it's bought
     */
    fun commit(reservationId: ReservationId, at: Instant): StockCommitted? {
        val hold = holds[reservationId] ?: return null
        if (!hold.pinned) {
            throw IllegalStateException("The hold for $reservationId on $productId isn't pinned")
        }
        return StockCommitted(productId, sequenceNumber = version + 1, createdAt = at, hold.quantity, reservationId)
    }

    /**
     * Gives back the stock held for a reservation.
     *
     * @param reservationId the reservation
     * @param reason why it's let go
     * @param at when it was let go
     * @return [StockReleased], or null if the reservation holds none
     */
    fun release(reservationId: ReservationId, reason: ReleaseReason, at: Instant): StockReleased? =
        holds[reservationId]?.let { hold ->
            StockReleased(
                productId,
                sequenceNumber = version + 1,
                createdAt = at,
                hold.quantity,
                reservationId,
                reason
            )
        }

    /**
     * Applies one of the product's stock events, which is how its stock changes, both live and
     * when its events are replayed.
     *
     * @param event the event, which must be the stock's next
     * @return the stock after the event
     * @throws IllegalStateException if the event is another product's, isn't the next, or could only
     * come from a bug, such as holding more than is available
     */
    fun applyEvent(event: InventoryEvent): InventoryItem {
        if (event.productId != productId) {
            throw IllegalStateException(
                "Event belongs to another product: " +
                "Product: $productId, " +
                "Event product: ${event.productId}"
            )
        }

        if (event.sequenceNumber != version + 1) {
            throw IllegalStateException(
                "Invalid sequence number: " +
                "Version: $version, " +
                "SequenceNumber: ${event.sequenceNumber}"
            )
        }

        if (event.quantity < 1) {
            throw IllegalStateException("Invalid quantity: ${event.quantity}")
        }

        val next = when (event) {
            is StockReceived -> applyReceived(event)
            is StockReturned -> applyReturned(event)
            is StockRemoved -> applyRemoved(event)
            is StockReserved -> applyReserved(event)
            is StockPinned -> applyPinned(event)
            is StockUnpinned -> copy(holds = holds + (event.reservationId to heldFor(event).copy(pinned = false)))
            is StockReleased -> {
                val _ = heldFor(event)
                copy(holds = holds - event.reservationId)
            }
            is StockCommitted -> applyCommitted(event)
        }
        return next.copy(version = event.sequenceNumber, updatedAt = latest(event.createdAt))
    }

    /** The later of [at] and [updatedAt], since an event can carry a time read before the item's latest one */
    private fun latest(at: Instant): Instant = updatedAt?.let { maxOf(it, at) } ?: at

    /**
     * Checks that the pin doesn't hold more than is on hand, rather than repeating [pin]'s rule,
     * so that pins saved before that rule still read
     */
    private fun applyPinned(event: StockPinned): InventoryItem {
        val pinned = copy(holds = holds + (event.reservationId to heldFor(event).copy(pinned = true)))
        val at = latest(event.createdAt)
        if (pinned.reservedAt(at) > onHand) {
            throw IllegalStateException(
                "Can't pin stock for ${event.reservationId}: On hand: $onHand, Reserved: ${pinned.reservedAt(at)}"
            )
        }
        return pinned
    }

    private fun applyReceived(event: StockReceived): InventoryItem {
        if (event.quantity > Int.MAX_VALUE - onHand) {
            throw IllegalStateException("Too much stock: On hand: $onHand, Received: ${event.quantity}")
        }
        return copy(onHand = onHand + event.quantity)
    }

    private fun applyReturned(event: StockReturned): InventoryItem {
        if (event.quantity > Int.MAX_VALUE - onHand) {
            throw IllegalStateException("Can't return stock: On hand: $onHand, Return: ${event.restockId}")
        }
        return copy(onHand = onHand + event.quantity)
    }

    private fun applyRemoved(event: StockRemoved): InventoryItem {
        if (event.quantity > availableAt(event.createdAt)) {
            throw IllegalStateException(
                "Not enough stock: Available: ${availableAt(event.createdAt)}, Removed: ${event.quantity}"
            )
        }
        return copy(onHand = onHand - event.quantity)
    }

    private fun applyReserved(event: StockReserved): InventoryItem {
        if (event.reservationId in holds || event.quantity > availableAt(event.createdAt)) {
            throw IllegalStateException(
                "Can't hold stock for ${event.reservationId}: Available: ${availableAt(event.createdAt)}, " +
                "Reserved: ${event.quantity}"
            )
        }
        return copy(holds = holds + (event.reservationId to Hold(event.quantity, event.expiresAt)))
    }

    private fun applyCommitted(event: StockCommitted): InventoryItem {
        val hold = heldFor(event)
        if (!hold.pinned) {
            throw IllegalStateException("The hold for ${event.reservationId} on $productId isn't pinned")
        }
        return copy(onHand = onHand - hold.quantity, holds = holds - event.reservationId)
    }

    /** The hold that [event] is about, which must be there with the same quantity */
    private fun heldFor(event: InventoryEvent): Hold {
        val reservationId = when (event) {
            is StockPinned -> event.reservationId
            is StockUnpinned -> event.reservationId
            is StockReleased -> event.reservationId
            is StockCommitted -> event.reservationId
            is StockReceived, is StockRemoved, is StockReturned, is StockReserved ->
                throw IllegalArgumentException("${event::class.simpleName} isn't about a hold")
        }
        val hold = holds[reservationId]
        if (hold == null || hold.quantity != event.quantity) {
            throw IllegalStateException("No hold of ${event.quantity} for $reservationId on $productId")
        }
        return hold
    }
}
