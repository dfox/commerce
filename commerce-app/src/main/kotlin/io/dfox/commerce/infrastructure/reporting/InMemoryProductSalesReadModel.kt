package io.dfox.commerce.infrastructure.reporting

import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.service.reporting.ProductSales
import io.dfox.commerce.service.reporting.ProductSalesReadModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Sales held in memory and kept up to date from order events. A rebuild and a live event can
 * overlap, so the lock keeps each change whole, and [ProductSales] counting each order once means
 * an event that's in both is harmless.
 */
class InMemoryProductSalesReadModel(
    private val orderRepository: OrderRepository
) : ProductSalesReadModel {
    private val lock = Mutex()

    private var sales = ProductSales.EMPTY

    override suspend fun findSales(): ProductSales = lock.withLock { sales }

    override suspend fun rebuild(): ProductSales =
        lock.withLock {
            sales = ProductSales.replay(orderRepository.findEvents())
            sales
        }

    /**
     * Keeps the sales up to date, until [scope] is cancelled. It subscribes before building from
     * history, so an order saved in between can't be missed.
     */
    fun launchIn(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) {
        orderRepository.events
            .onSubscription { val _ = rebuild() }
            .collect { event -> lock.withLock { sales = sales.apply(event) } }
    }
}
