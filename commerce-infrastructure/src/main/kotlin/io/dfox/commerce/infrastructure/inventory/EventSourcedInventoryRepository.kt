package io.dfox.commerce.infrastructure.inventory

import io.dfox.commerce.infrastructure.avro.RemoteAvro
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.StockChange
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.inventory.InventoryItem
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.inventory.StockReturned
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec

/**
 * Each product's stock saved as its events in the stock topic, which is its ledger, with each
 * product's current stock and events kept in the store, each event under its own key. A command
 * is handled and its event saved holding the product's lock, so changes to one product take turns
 * and others don't wait. Each restock a product has taken back is kept under its own key too, so the same
 * restock can't come back twice without the item growing with every return.
 */
class EventSourcedInventoryRepository(
    stock: AggregateLog<InventoryEvent> = AggregateLog(InMemoryEventLog(TopicSpecs.stock)),
    store: Store = InMemoryStore()
) : EventSourcedRepository<ProductId, InventoryEvent>(stock, store, InventoryEvent::productId), InventoryRepository {

    override suspend fun findItem(productId: ProductId): InventoryItem? =
        read(productId) { store.find(ITEMS, productId.toString()) }

    override suspend fun findItems(productIds: Set<ProductId>): Map<ProductId, InventoryItem> =
        read { store.findAll(ITEMS, productIds.map { it.toString() }).values.associateBy { it.productId } }

    // An item's first event is its version 1
    override suspend fun findEvents(productId: ProductId, fromSequenceNumber: Int): List<InventoryEvent> =
        read(productId) {
            val item = store.find(ITEMS, productId.toString())
            if (item == null) {
                emptyList()
            }
            else {
                val keys = (fromSequenceNumber.coerceAtLeast(1)..item.version).map { eventKey(productId, it) }
                val found = store.findAll(EVENTS, keys)
                keys.map { key -> found[key] ?: throw IllegalStateException("No event $key, though its item is past it") }
            }
        }

    /** A change is saved on the node that owns the product, under its lock, since many checkouts change one product at once */
    private val changes = saves(
        name = "change",
        keyOf = { (productId, _): Pair<ProductId, StockChange> -> productId },
        encode = { (productId, change) -> RemoteAvro.encodeStockChange(productId, change) },
        decode = RemoteAvro::decodeStockChange,
        family = InventoryError::class
    ) { (productId, change) -> change(productId, change) }

    override suspend fun change(productId: ProductId, change: StockChange): Result<Unit, InventoryError> =
        saving(changes, productId to change) {
            change.decide(store.find(ITEMS, productId.toString()) ?: InventoryItem.create(productId))
                .andThen { event -> refuseRepeatedReturn(event) }
                .andThen { event ->
                    event?.let { record(it) }
                    Ok(Unit)
                }
        }

    /** [event], unless it takes back a restock that the product already has */
    private suspend fun refuseRepeatedReturn(event: InventoryEvent?): Result<InventoryEvent?, InventoryError> =
        if (event is StockReturned && store.find(RETURNS, returnKey(event)) != null) {
            Err(StockAlreadyReturned(event.restockId))
        }
        else {
            Ok(event)
        }

    override suspend fun readAhead(events: List<InventoryEvent>, batch: StoreBatch) =
        batch.readAhead(ITEMS, events.map { it.productId.toString() })

    override suspend fun apply(event: InventoryEvent, batch: StoreBatch) {
        val key = event.productId.toString()
        val item = batch.find(ITEMS, key) ?: InventoryItem.create(event.productId)
        batch.put(ITEMS, key, item.applyEvent(event))
        batch.put(EVENTS, eventKey(event.productId, event.sequenceNumber), event)
        if (event is StockReturned) {
            batch.put(RETURNS, returnKey(event), event)
        }
    }

    companion object {
        val ITEMS = ValueSpec<InventoryItem>("inventory-items")
        val EVENTS = ValueSpec<InventoryEvent>("stock-events")
        val RETURNS = ValueSpec<InventoryEvent>("stock-returns")

        private fun eventKey(productId: ProductId, sequenceNumber: Int) = "$productId/$sequenceNumber"

        private fun returnKey(event: StockReturned) = "${event.productId}/${event.restockId}"
    }
}
