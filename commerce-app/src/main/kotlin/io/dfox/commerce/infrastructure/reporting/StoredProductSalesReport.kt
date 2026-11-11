package io.dfox.commerce.infrastructure.reporting

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.LogPosition
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.DeadLetterRecorder
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.infrastructure.store.ValueSpec
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.reporting.ProductSales
import io.dfox.commerce.service.reporting.ProductSalesLine
import io.dfox.commerce.service.reporting.ProductSalesReport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

/**
 * Sales kept in a store and kept up to date from sales' log by a subscription: each product's
 * line, the number of orders, and how far through the log they've got. An event at or before that
 * place has been counted already, so one that's delivered again, or that a rebuild has read, is
 * passed over, without remembering every order. A rebuild reads the whole log again and can
 * overlap the subscription, so the lock keeps each change whole.
 */
class StoredProductSalesReport(
    private val salesLog: EventLog<SalesIntegrationEvent>,
    serviceLog: ServiceLog,
    private val store: Store = InMemoryStore(),
    deadLetters: DeadLetterRecorder = DeadLetterRecorder.NONE
) : ProductSalesReport {
    private val lock = Mutex()

    // The total, once read from the store, which is kept so the admin page can follow it
    private val revenue = MutableStateFlow<Money?>(null)

    // Where the sales have got to in each stream of the log, once read from the store. Only
    // touched under the lock, and null when a failed write leaves it unknown.
    private var reached: Map<String, LogPosition>? = null

    val subscription = Subscription.withRecords("product-sales", salesLog, serviceLog, deadLetters) { record, event ->
        lock.withLock { count(record, event) }
        Ok(Unit)
    }

    override suspend fun findSales(): ProductSales = lock.withLock { load() }

    override suspend fun rebuild(): ProductSales =
        lock.withLock {
            val positions = mutableMapOf<String, LogPosition>()
            val sales = ProductSales.replay(
                salesLog.readAll().map { record ->
                    positions[record.position.stream] = record.position
                    eventOf(record)
                }
            )
            val changes = StoreChanges()
            // Products are never deleted, so this is never more than the catalog
            store.findMembers(SOLD, after = null, limit = Int.MAX_VALUE)
                .filter { key -> ProductId(Uuid.parse(key)) !in sales.byProduct }
                .forEach { key -> changes.delete(LINES, key).unindex(SOLD, key) }
            write(changes, sales.byProduct, sales.orders, positions)
            revenue.value = sales.revenue
            sales
        }

    /** Builds the sales from sales' log if the store has none yet, as when it's new */
    suspend fun buildIfNew() {
        if (store.findPositions(PROGRESS).isEmpty()) {
            val _ = rebuild()
        }
    }

    // Most events change no product's revenue, such as a return being accepted
    override fun followRevenue(): Flow<Money> =
        flow {
            lock.withLock {
                if (revenue.value == null) {
                    revenue.value = load().revenue
                }
            }
            emitAll(revenue.filterNotNull())
        }.distinctUntilChanged()

    /** Counts [event], unless the sales have got past [record] already */
    private suspend fun count(record: LogRecord<SalesIntegrationEvent>, event: SalesIntegrationEvent) {
        val positions = reached ?: store.findPositions(PROGRESS).mapValues { (_, encoded) -> salesLog.positionOf(encoded) }
        if (positions[record.position.stream]?.reaches(record.position) == true) {
            return
        }
        val total = revenue.value ?: load().revenue
        val keys = ProductSales.productsChangedBy(event).map { it.toString() }
        val before = ProductSales.of(
            store.findAll(LINES, keys).mapKeys { (key, _) -> ProductId(Uuid.parse(key)) },
            store.find(ORDERS, ALL) ?: 0
        )
        val after = before.apply(event)
        write(StoreChanges(), after.byProduct, after.orders, positions + (record.position.stream to record.position))
        revenue.value = total + after.revenue - before.revenue
    }

    /** Writes [lines], [orders] and [positions] with [changes], all at once */
    private suspend fun write(
        changes: StoreChanges,
        lines: Map<ProductId, ProductSalesLine>,
        orders: Int,
        positions: Map<String, LogPosition>
    ) {
        lines.forEach { (productId, line) ->
            changes.put(LINES, productId.toString(), line).index(SOLD, productId.toString())
        }
        changes.put(ORDERS, ALL, orders)
        positions.values.forEach { position -> changes.position(PROGRESS, position.stream, position.encoded()) }
        try {
            store.write(changes)
        } catch (e: Exception) {
            // It may or may not have reached the store, so where the sales got to is read again
            reached = null
            throw e
        }
        reached = positions
    }

    /** Every product's sales, as the store has them */
    private suspend fun load(): ProductSales {
        val keys = store.findMembers(SOLD, after = null, limit = Int.MAX_VALUE)
        val lines = store.findAll(LINES, keys).mapKeys { (key, _) -> ProductId(Uuid.parse(key)) }
        return ProductSales.of(lines, store.find(ORDERS, ALL) ?: 0)
    }

    /** Every reader knows sales' events, so a record that can't be read means the log is corrupt */
    private fun eventOf(record: LogRecord<SalesIntegrationEvent>): SalesIntegrationEvent =
        record.event.getOrElse { error ->
            throw IllegalStateException("${record.log} ${record.position} can't be read: ${error.reason}")
        }

    companion object {
        val LINES = ValueSpec<ProductSalesLine>("product-sales")
        val ORDERS = ValueSpec<Int>("sales-orders")
        const val SOLD = "products-sold"

        // The sales aren't a log's copy, so their place in sales' log is kept under a name of their own
        const val PROGRESS = "product-sales"

        private const val ALL = "all"
    }
}
