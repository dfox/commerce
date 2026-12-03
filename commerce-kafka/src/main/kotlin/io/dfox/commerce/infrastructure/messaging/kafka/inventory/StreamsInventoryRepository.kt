package io.dfox.commerce.infrastructure.messaging.kafka.inventory

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.inventory.InventoryItem
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.inventory.StockChange
import io.dfox.commerce.infrastructure.messaging.kafka.CommandReply
import io.dfox.commerce.infrastructure.messaging.kafka.StockSpec
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates

/**
 * Each product's stock, changed through Kafka Streams. The task that owns a product's partition
 * runs each change on it in turn, so changes from many checkouts never conflict, and only that
 * product's changes wait for each other. Reads come from this node's copy of every product's stock.
 *
 * @param aggregates the aggregates' topology, which runs the saves and holds this node's copy
 */
class StreamsInventoryRepository(private val aggregates: StreamsAggregates) : InventoryRepository {

    private val spec = StockSpec.spec

    /** Reads the product's stock from this node's copy */
    override suspend fun findItem(productId: ProductId): InventoryItem? = aggregates.find(spec, productId.toString())

    /** Reads each product's stock from this node's copy */
    override suspend fun findItems(productIds: Set<ProductId>): Map<ProductId, InventoryItem> =
        productIds.mapNotNull { productId -> findItem(productId) }.associateBy { it.productId }

    /** Reads the events from the history this node's copy keeps. An item's first event is its version 1. */
    override suspend fun findEvents(productId: ProductId, fromSequenceNumber: Int): List<InventoryEvent> =
        findItem(productId)
            ?.let { item -> aggregates.findEvents(spec, productId.toString(), fromSequenceNumber.coerceAtLeast(1), item.version) }
            .orEmpty()

    /** Sends the change as a command, which the task that owns the product's partition runs on the stock as it is */
    override suspend fun change(productId: ProductId, change: StockChange): Result<Unit, InventoryError> =
        when (val reply = aggregates.handle(StockSpec.commands, productId to change)) {
            is CommandReply.Handled -> Ok(Unit)
            is CommandReply.Rejected ->
                Err(
                    reply.error as? InventoryError
                        ?: throw IllegalStateException("A stock change was refused with ${reply.error}")
                )
            is CommandReply.Refused -> throw IllegalStateException("A product's stock refused its own event: ${reply.reason}")
            // Only a save that proposes an event gets these
            CommandReply.Accepted, CommandReply.AlreadyExists, CommandReply.Removed, CommandReply.NotFound, is CommandReply.Conflict, is CommandReply.Duplicate,
            is CommandReply.Answered ->
                throw IllegalStateException("Stock is changed by commands, but got $reply")
        }
}