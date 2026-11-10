package io.dfox.commerce.infrastructure.inventory

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.inventory.InventoryItem
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryLogTransactions
import io.dfox.commerce.infrastructure.messaging.TopicRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import java.util.concurrent.ConcurrentHashMap

/**
 * Each product's stock saved as its events in the stock topic, which is its ledger, with each
 * product's current stock and events held in memory. A change is decided and saved holding the
 * product's lock, so changes to one product take turns and others don't wait.
 */
class TopicInventoryRepository(
    stock: AggregateLog<InventoryEvent> = AggregateLog(InMemoryEventLog(TopicSpecs.stock), InMemoryLogTransactions)
) : TopicRepository<ProductId, InventoryEvent>(stock, InventoryEvent::productId), InventoryRepository {

    private class Stored(val item: InventoryItem, val events: List<InventoryEvent>)

    private val storedById = ConcurrentHashMap<ProductId, Stored>()

    override suspend fun findItem(productId: ProductId): InventoryItem? = read(productId) { storedById[productId]?.item }

    override suspend fun findItems(productIds: Set<ProductId>): Map<ProductId, InventoryItem> =
        productIds.mapNotNull { id -> findItem(id)?.let { id to it } }.toMap()

    override suspend fun findEvents(productId: ProductId, fromSequenceNumber: Int): List<InventoryEvent> =
        read(productId) { storedById[productId]?.events?.filter { it.sequenceNumber >= fromSequenceNumber }.orEmpty() }

    override suspend fun change(
        productId: ProductId,
        decide: (InventoryItem) -> Result<InventoryEvent?, InventoryError>
    ): Result<Unit, InventoryError> =
        withLock(productId) {
            decide(storedById[productId]?.item ?: InventoryItem.create(productId)).map { event ->
                event?.let { record(it) }
                Unit
            }
        }

    override fun apply(event: InventoryEvent) {
        val _ = storedById.compute(event.productId) { productId, stored ->
            val item = stored?.item ?: InventoryItem.create(productId)
            Stored(item.applyEvent(event), stored?.events.orEmpty() + event)
        }
    }

    override fun forget(key: ProductId) {
        val _ = storedById.remove(key)
    }
}
