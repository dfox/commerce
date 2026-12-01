package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrThrow
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.inventory.InventoryItem
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.inventory.StockChange
import io.dfox.commerce.domain.inventory.StockReturned
import io.dfox.commerce.infrastructure.avro.RemoteAvro
import io.dfox.commerce.infrastructure.avro.StockAvro
import io.dfox.commerce.infrastructure.avro.StoredInventoryItemAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs

/**
 * Each product's stock, which takes commands, since many checkouts change one product at once and
 * none of them should conflict. The task runs each change on the stock as it is, or as it would be
 * with none, and keeps every event, so a product's history can be read. Each restock a product has
 * taken back is a note, so the same restock can't come back twice.
 */
internal object StockSpec {
    /** The note that [event]'s restock came back to its product */
    private fun returnedOf(event: StockReturned) = "returned/${event.productId}/${event.restockId}"

    /** How products' stock are saved */
    val spec = AggregateSpec<InventoryEvent, InventoryItem>(
        name = TopicSpecs.stock.name,
        events = StockAvro,
        state = StoredInventoryItemAvro,
        keyOf = { event -> event.productId.toString() },
        sequenceNumberOf = InventoryEvent::sequenceNumber,
        // Stock is never proposed as events, so nothing is checked as a creation
        creates = { false },
        versionOf = InventoryItem::version,
        apply = { current, event -> (current ?: InventoryItem.create(event.productId)).applyEvent(event) },
        keepsHistory = true,
        refusalOf = { event, held ->
            if (event is StockReturned && held.note(returnedOf(event)) != null) StockAlreadyReturned(event.restockId) else null
        },
        notesOf = { event -> if (event is StockReturned) mapOf(returnedOf(event) to "") else emptyMap() }
    )

    /** How changes to a product's stock are run as commands */
    val commands = CommandSpec<Pair<ProductId, StockChange>, InventoryEvent, InventoryItem>(
        aggregate = spec,
        encode = { (productId, change) -> RemoteAvro.encodeStockChange(productId, change) },
        decode = { bytes ->
            RemoteAvro.decodeStockChange(bytes).getOrThrow { error -> IllegalStateException("A stock change can't be read: ${error.reason}") }
        },
        keyOf = { (productId, _) -> productId.toString() },
        decide = { current, (productId, change) -> change.decide(current ?: InventoryItem.create(productId)) }
    )
}
