package io.dfox.commerce.infrastructure.inventory

import io.dfox.commerce.infrastructure.avro.InventoryAvro
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.inventory.RestockRepository
import io.dfox.commerce.domain.inventory.RestockRepositoryError
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedAggregateRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec

/**
 * Each finished restock, by its ID. Finishing one is what inventory tells the other contexts, so
 * the inventory topic is where it's saved, and saving it is publishing it.
 */
class EventSourcedRestockRepository(
    inventory: AggregateLog<InventoryIntegrationEvent> =
        AggregateLog(InMemoryEventLog(TopicSpecs.inventory)),
    store: Store = InMemoryStore()
) : EventSourcedAggregateRepository<RestockId, InventoryIntegrationEvent, RestockRepositoryError>(
    aggregates = inventory,
    store,
    keyOf = ::restockOf,
    mapping = InventoryAvro,
    family = RestockRepositoryError::class
), RestockRepository {

    override suspend fun findRestock(restockId: RestockId): StockRestocked? =
        read(restockId) { store.find(RESTOCKS, restockId.toString()) }

    override suspend fun save(restocked: StockRestocked): Result<Unit, RestockRepositoryError> =
        saving(restocked) {
            if (store.find(RESTOCKS, restocked.restockId.toString()) != null) {
                Err(StockAlreadyReturned(restocked.restockId))
            }
            else {
                record(restocked)
                Ok(Unit)
            }
        }

    // Inventory's topic holds only finished restocks, so this is the save above for any event in it
    override suspend fun save(event: InventoryIntegrationEvent): Result<Unit, RestockRepositoryError> =
        when (event) {
            is StockRestocked -> save(restocked = event)
        }

    override suspend fun apply(event: InventoryIntegrationEvent, batch: StoreBatch) {
        when (event) {
            is StockRestocked -> batch.put(RESTOCKS, event.restockId.toString(), event)
        }
    }

    companion object {
        val RESTOCKS = ValueSpec<StockRestocked>("restocks")
    }
}

/** The restock each of inventory's integration events is about */
private fun restockOf(event: InventoryIntegrationEvent): RestockId =
    when (event) {
        is StockRestocked -> event.restockId
    }
