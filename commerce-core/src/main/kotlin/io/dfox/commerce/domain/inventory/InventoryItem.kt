package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.published.ProductId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import kotlin.time.Instant

/** A product's stock at a moment in time, with holds that have run out counted as available. */
data class StockLevel(val onHand: Int, val reserved: Int) {
    val available: Int
        get() = onHand - reserved
}

/**
 * Stock held for one reservation until [expiresAt]. A pinned hold doesn't run out, because its
 * holder is buying it.
 */
data class Hold(val quantity: Int, val expiresAt: Instant, val pinned: Boolean = false) {
    init {
        if (quantity < 1) {
            throw IllegalArgumentException("Invalid quantity: $quantity")
        }
    }

    /** Whether it still holds its stock at [at], rather than having run out */
    fun isLiveAt(at: Instant): Boolean = pinned || at < expiresAt
}

/**
 * One product's stock. [version] is the sequence number of its latest event, or 0 if none, and
 * [updatedAt] the latest time any of its events happened, or null if none. [holds] are its stock held for reservations, by reservation. Which restocks it has taken back
 * isn't kept here, since that grows with every return: its repository refuses the same restock
 * twice, as it would a duplicate.
 *
 * Expiry is logical first: a hold that has run out stops counting against what's available at
 * once, and stays among [holds] only until something releases it. It can't be pinned or bought,
 * so its stock is free for another hold or to be removed.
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
            throw IllegalStateException("Invalid stock: On hand: $onHand")
        }
    }

    companion object {
        fun create(productId: ProductId) = InventoryItem(productId, 0, 0)

        /**
         * An item a store kept, from the properties of one it saved. Only stores may call this
         * (enforced by SourceRulesTest), since everything else changes stock through its events.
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

    /** What's held at [at], leaving out holds that have run out */
    fun reservedAt(at: Instant): Int = holds.values.filter { it.isLiveAt(at) }.sumOf { it.quantity }

    fun availableAt(at: Instant): Int = onHand - reservedAt(at)

    fun stockAt(at: Instant): StockLevel = StockLevel(onHand, reservedAt(at))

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
     * Takes back [quantity], such as items a customer returned, under [restockId]. Saving it is
     * refused if the product took back the same restock already, so a step that's repeated after a
     * failure can't add it twice.
     */
    /**
     * Receives [quantity] as the product's first stock, or does nothing, giving null, if it has
     * had stock before. A seed can then be run again, or by two nodes at once, without the stock
     * being received twice, since the product's task runs one command at a time.
     */
    fun receiveFirst(quantity: Int, at: Instant): Result<StockReceived?, InventoryError> =
        if (version > 0) Ok(null) else receive(quantity, at)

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

    /** Only stock that isn't held can be removed, so a checkout can always get what it holds. */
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
     * Holds [quantity] for [reservationId] until [expiresAt]. Holding for the same reservation
     * again does nothing, so a step that's repeated can't hold twice.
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
     * Stops the hold for [reservationId] running out, while it's bought. A hold that has run out,
     * or that's gone, can't be bought any more. Pinning a pinned hold does nothing.
     *
     * A hold that had run out by [updatedAt] is refused too, even if [at] is earlier. [at] is read
     * before the request reaches the item, and in between another hold may have been given the
     * stock this one let go, so pinning it then would sell that stock twice.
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

    /** Lets the hold for [reservationId] run out again, or nothing if it isn't pinned */
    fun unpin(reservationId: ReservationId, at: Instant): StockUnpinned? =
        holds[reservationId]
            ?.takeIf { it.pinned }
            ?.let { hold -> StockUnpinned(productId, sequenceNumber = version + 1, createdAt = at, hold.quantity, reservationId) }

    /**
     * Sells the pinned hold for [reservationId], or nothing if it has no hold, which means it
     * has already been sold, since a pinned hold can't be released or run out.
     *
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

    /** Gives back the stock held for [reservationId], or nothing if it holds none */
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
