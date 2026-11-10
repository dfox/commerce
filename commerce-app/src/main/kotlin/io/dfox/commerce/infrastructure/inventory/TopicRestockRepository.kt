package io.dfox.commerce.infrastructure.inventory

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
import io.dfox.commerce.infrastructure.messaging.InMemoryLogTransactions
import io.dfox.commerce.infrastructure.messaging.TopicRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import java.util.concurrent.ConcurrentHashMap

/**
 * Each finished restock, by its ID. Finishing one is what inventory tells the other contexts, so
 * the inventory topic is where it's saved, and saving it is publishing it.
 */
class TopicRestockRepository(
    inventory: AggregateLog<InventoryIntegrationEvent> =
        AggregateLog(InMemoryEventLog(TopicSpecs.inventory), InMemoryLogTransactions)
) : TopicRepository<RestockId, InventoryIntegrationEvent>(inventory, ::restockOf), RestockRepository {

    private val restocks = ConcurrentHashMap<RestockId, StockRestocked>()

    override suspend fun findRestock(restockId: RestockId): StockRestocked? = read(restockId) { restocks[restockId] }

    override suspend fun save(restocked: StockRestocked): Result<Unit, RestockRepositoryError> =
        withLock(restocked.restockId) {
            if (restocks.containsKey(restocked.restockId)) {
                Err(StockAlreadyReturned(restocked.restockId))
            }
            else {
                record(restocked)
                Ok(Unit)
            }
        }

    override fun apply(event: InventoryIntegrationEvent) {
        when (event) {
            is StockRestocked -> {
                val _ = restocks.putIfAbsent(event.restockId, event)
            }
        }
    }

    override fun forget(key: RestockId) {
        val _ = restocks.remove(key)
    }
}

/** The restock each of inventory's integration events is about */
private fun restockOf(event: InventoryIntegrationEvent): RestockId =
    when (event) {
        is StockRestocked -> event.restockId
    }
