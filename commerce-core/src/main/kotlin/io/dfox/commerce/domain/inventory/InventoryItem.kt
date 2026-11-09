package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.catalog.published.ProductId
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
 * [restockIds] are the stock taken back so far, so that the same stock can't come back twice.
 */
@ConsistentCopyVisibility
data class InventoryItem private constructor(
    val productId: ProductId,
    val version: Int,
    val onHand: Int,
    val reserved: Int,
    val restockIds: Set<RestockId> = emptySet()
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
     * Takes back [quantity], such as items a customer returned, under [restockId]. The same
     * restock can only happen once, so a step that's repeated after a failure can't add it twice.
     */
    fun returnStock(quantity: Int, restockId: RestockId, at: Instant): Result<StockReturned, InventoryError> =
        if (quantity < 1) {
            Err(InvalidStockQuantity(quantity))
        }
        else if (restockId in restockIds) {
            Err(StockAlreadyReturned(restockId))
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
                if (event.quantity > Int.MAX_VALUE - onHand || event.restockId in restockIds) {
                    throw IllegalStateException("Can't return stock: On hand: $onHand, Return: ${event.restockId}")
                }
                copy(version = nextVersion, onHand = onHand + event.quantity, restockIds = restockIds + event.restockId)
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
