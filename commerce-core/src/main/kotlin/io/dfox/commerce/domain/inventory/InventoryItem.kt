package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.order.ReturnId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import kotlin.time.Instant

/** A product's stock at a moment in time, with reservations that are due to expire released. */
data class StockLevel(val onHand: Int, val reserved: Int) {
    val available: Int
        get() = onHand - reserved
}

/**
 * One product's stock. [version] is the sequence number of its latest event, or 0 if none.
 * [returnIds] are the returns whose items have come back, so that one can't come back twice.
 */
@ConsistentCopyVisibility
data class InventoryItem private constructor(
    val productId: ProductId,
    val version: Int,
    val onHand: Int,
    val reserved: Int,
    val returnIds: Set<ReturnId> = emptySet()
) {
    val available: Int
        get() = onHand - reserved

    init {
        if (reserved !in 0..onHand) {
            throw IllegalStateException("Invalid stock: On hand: $onHand, Reserved: $reserved")
        }
    }

    companion object {
        fun create(productId: ProductId) = InventoryItem(productId, 0, 0, 0)
    }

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
     * Takes back [quantity] that a customer returned under [returnId]. A return can only come back
     * once, so a step that's repeated after a failure can't add the stock twice.
     */
    fun returnStock(quantity: Int, returnId: ReturnId, at: Instant): Result<StockReturned, InventoryError> =
        if (quantity < 1) {
            Err(InvalidStockQuantity(quantity))
        }
        else if (returnId in returnIds) {
            Err(StockAlreadyReturned(returnId))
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
                returnId
            ))
        }

    /** Only stock that isn't reserved can be removed, so a checkout can always get what it holds. */
    fun remove(quantity: Int, at: Instant): Result<StockRemoved, InventoryError> =
        if (quantity < 1) {
            Err(InvalidStockQuantity(quantity))
        }
        else if (quantity > available) {
            Err(InsufficientStock(listOf(StockShortage(productId, quantity, available))))
        }
        else {
            Ok(StockRemoved(
                productId,
                sequenceNumber = version + 1,
                createdAt = at,
                quantity
            ))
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
        val nextVersion = version + 1
        return when (event) {
            is StockReceived -> {
                if (event.quantity > Int.MAX_VALUE - onHand) {
                    throw IllegalStateException(
                        "Too much stock: On hand: $onHand, Received: ${event.quantity}"
                    )
                }
                copy(version = nextVersion, onHand = onHand + event.quantity)
            }
            is StockReturned -> {
                if (event.quantity > Int.MAX_VALUE - onHand || event.returnId in returnIds) {
                    throw IllegalStateException("Can't return stock: On hand: $onHand, Return: ${event.returnId}")
                }
                copy(version = nextVersion, onHand = onHand + event.quantity, returnIds = returnIds + event.returnId)
            }
            is StockRemoved -> {
                if (event.quantity > available) {
                    throw IllegalStateException(
                        "Not enough stock: Available: $available, Removed: ${event.quantity}"
                    )
                }
                copy(version = nextVersion, onHand = onHand - event.quantity)
            }
            is StockReserved -> {
                if (event.quantity > available) {
                    throw IllegalStateException(
                        "Not enough stock: Available: $available, Reserved: ${event.quantity}"
                    )
                }
                copy(version = nextVersion, reserved = reserved + event.quantity)
            }
            is StockReleased ->
                copy(version = nextVersion, reserved = reserved - event.quantity)
            is StockCommitted ->
                copy(
                    version = nextVersion,
                    onHand = onHand - event.quantity,
                    reserved = reserved - event.quantity
                )
        }
    }
}
