package io.dfox.commerce.infrastructure.reporting

import com.github.michaelbull.result.Ok
import io.dfox.commerce.domain.IntegrationEventLog
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.Subscription
import io.dfox.commerce.service.reporting.ProductSales
import io.dfox.commerce.service.reporting.ProductSalesReadModel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Sales held in memory and kept up to date from sales' outbox by a subscription. A rebuild reads
 * the whole outbox again, and can overlap the subscription, so the lock keeps each change whole,
 * and [ProductSales] counting each order once means an event that's in both is harmless.
 */
class InMemoryProductSalesReadModel(
    private val salesLog: IntegrationEventLog<SalesIntegrationEvent>
) : ProductSalesReadModel {
    private val lock = Mutex()

    private var sales = ProductSales.EMPTY

    val subscription = Subscription("product-sales", salesLog) { event ->
        lock.withLock { sales = sales.apply(event) }
        Ok(Unit)
    }

    override suspend fun findSales(): ProductSales = lock.withLock { sales }

    override suspend fun rebuild(): ProductSales =
        lock.withLock {
            sales = ProductSales.replay(readAll())
            sales
        }

    private suspend fun readAll(): List<SalesIntegrationEvent> {
        val events = mutableListOf<SalesIntegrationEvent>()
        do {
            val batch = salesLog.readAfter(events.size.toLong(), BATCH_SIZE)
            events += batch.map { it.event }
        } while (batch.size == BATCH_SIZE)
        return events
    }

    private companion object {
        const val BATCH_SIZE = 500
    }
}
