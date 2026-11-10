package io.dfox.commerce.infrastructure.reporting

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.messaging.EventCodecs
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.reporting.ProductSales
import io.dfox.commerce.service.reporting.ProductSalesReport
import io.dfox.commerce.domain.Money
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Sales held in memory and kept up to date from sales' log by a subscription, along with the
 * revenue they add up to. A rebuild reads the whole log again, and can overlap the subscription,
 * so the lock keeps each change whole, and [ProductSales] counting each order once means an event
 * that's in both is harmless.
 */
class InMemoryProductSalesReport(
    private val salesLog: EventLog,
    serviceLog: ServiceLog
) : ProductSalesReport {
    private val lock = Mutex()

    private val sales = MutableStateFlow(ProductSales.EMPTY)

    val subscription = Subscription("product-sales", salesLog, EventCodecs.sales, serviceLog) { event ->
        lock.withLock { sales.value = sales.value.apply(event) }
        Ok(Unit)
    }

    override suspend fun findSales(): ProductSales = sales.value

    override suspend fun rebuild(): ProductSales =
        lock.withLock {
            sales.value = ProductSales.replay(readAll())
            sales.value
        }

    // Most events change no product's revenue, such as a return being accepted
    override fun followRevenue(): Flow<Money> = sales.map { it.revenue }.distinctUntilChanged()

    /** Sales' log was written by its codec, so a record it can't read means the log is corrupt */
    private suspend fun readAll(): List<SalesIntegrationEvent> =
        salesLog.readAll().map { record ->
            EventCodecs.sales.decode(record.value).getOrElse { error ->
                throw IllegalStateException("${record.log} ${record.position} can't be read: ${error.reason}")
            }
        }
}
