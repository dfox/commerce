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
import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.messaging.SoleOwner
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
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

/**
 * Sales kept in a store and kept up to date from sales' log by a subscription: each product's
 * line, the number of orders, and how far through the log they've got. An event at or before that
 * place has been counted already, so one that's delivered again, or that a rebuild has read, is
 * passed over, without remembering every order. A rebuild reads the whole log again and can
 * overlap the subscription, so the lock keeps each change whole.
 *
 * Each stream of the log is counted on its own, under keys of its own, and the streams are added
 * up when the sales are read. A sale and its refunds have the same key, so they're in the same
 * stream. Nodes that share the store each count the streams they handle, and never write the
 * same value.
 */
class StoredProductSalesReport(
    private val salesLog: EventLog<SalesIntegrationEvent>,
    serviceLog: ServiceLog,
    private val store: Store = InMemoryStore(),
    deadLetters: DeadLetterRecorder = DeadLetterRecorder.NONE,
    private val ownership: Ownership = SoleOwner
) : ProductSalesReport {
    private val lock = Mutex()

    // The total, once read from the store, which is kept so the admin page can follow it
    private val revenue = MutableStateFlow<Money?>(null)

    // Where the sales have got to in each stream of the log, once read from the store. Only
    // touched under the lock, and null when a failed write leaves it unknown.
    private var reached: Map<String, LogPosition>? = null

    val subscription = Subscription.withRecords("product-sales", salesLog, serviceLog, deadLetters, ownership) { record, event ->
        lock.withLock { count(record, event) }
        Ok(Unit)
    }

    override suspend fun findSales(): ProductSales = lock.withLock { load() }

    override suspend fun rebuild(): ProductSales =
        lock.withLock {
            val positions = mutableMapOf<String, LogPosition>()
            val byStream = salesLog.streams().associateWithTo(mutableMapOf()) { ProductSales.EMPTY }
            salesLog.readAll().collect { record ->
                positions[record.position.stream] = record.position
                byStream[record.position.stream] = byStream.getValue(record.position.stream).apply(eventOf(record))
            }
            val sales = byStream.values.fold(ProductSales.EMPTY, ProductSales::plus)
            val changes = StoreChanges()
            // Products are never deleted, so this is never more than the catalog
            store.findMembers(SOLD, after = null, limit = Int.MAX_VALUE)
                .map { key -> ProductId(Uuid.parse(key)) }
                .forEach { productId ->
                    if (productId !in sales.byProduct) {
                        changes.unindex(SOLD, productId.toString())
                    }
                    byStream.forEach { (stream, counted) ->
                        if (productId !in counted.byProduct) {
                            changes.delete(LINES, lineKey(productId, stream))
                        }
                    }
                }
            write(changes, byStream, positions, known = emptyMap())
            revenue.value = sales.revenue
            sales
        }

    /** Builds the sales from sales' log if the store has none yet, as when it's new */
    suspend fun buildIfNew() {
        if (store.findPositions(PROGRESS).isEmpty()) {
            val _ = rebuild()
        }
    }

    // Most events change no product's revenue, such as a return being accepted. With other nodes
    // counting other streams, the total is read from the store now and then too, to see theirs.
    override fun followRevenue(): Flow<Money> =
        flow {
            lock.withLock {
                if (revenue.value == null) {
                    revenue.value = load().revenue
                }
            }
            if (ownership.owned() == null) {
                emitAll(revenue.filterNotNull())
            }
            else {
                emitAll(merge(revenue.filterNotNull(), othersRevenue()))
            }
        }.distinctUntilChanged()

    /** The total as the store has it, with what other nodes have counted, every [REVENUE_REFRESH] */
    private fun othersRevenue(): Flow<Money> =
        flow {
            while (true) {
                delay(REVENUE_REFRESH)
                emit(lock.withLock { load().revenue })
            }
        }

    /** Counts [event], unless the sales have got past [record] already */
    private suspend fun count(record: LogRecord<SalesIntegrationEvent>, event: SalesIntegrationEvent) {
        val positions = reached ?: store.findPositions(PROGRESS).mapValues { (_, encoded) -> salesLog.positionOf(encoded) }
        if (positions[record.position.stream]?.reaches(record.position) == true) {
            return
        }
        val total = revenue.value ?: load().revenue
        val stream = record.position.stream
        val products = ProductSales.productsChangedBy(event)
        val found = store.findAll(LINES, products.map { lineKey(it, stream) })
        val before = ProductSales.of(
            products.mapNotNull { productId -> found[lineKey(productId, stream)]?.let { productId to it } }.toMap(),
            store.find(ORDERS, stream) ?: 0
        )
        val after = before.apply(event)
        // Only this stream's place is written, since another node may be counting the others
        write(StoreChanges(), mapOf(stream to after), mapOf(stream to record.position), known = positions)
        revenue.value = total + after.revenue - before.revenue
    }

    /**
     * Writes each stream's sales in [byStream] and [positions] with [changes], all at once, and
     * remembers them with the places already [known]
     */
    private suspend fun write(
        changes: StoreChanges,
        byStream: Map<String, ProductSales>,
        positions: Map<String, LogPosition>,
        known: Map<String, LogPosition>
    ) {
        byStream.forEach { (stream, sales) ->
            sales.byProduct.forEach { (productId, line) ->
                changes.put(LINES, lineKey(productId, stream), line).index(SOLD, productId.toString())
            }
            changes.put(ORDERS, stream, sales.orders)
        }
        positions.values.forEach { position -> changes.position(PROGRESS, position.stream, position.encoded()) }
        try {
            store.write(changes)
        } catch (e: Exception) {
            // It may or may not have reached the store, so where the sales got to is read again
            reached = null
            throw e
        }
        reached = known + positions
    }

    /** Every product's sales, as the store has them, with every stream's added up */
    private suspend fun load(): ProductSales {
        val products = store.findMembers(SOLD, after = null, limit = Int.MAX_VALUE).map { ProductId(Uuid.parse(it)) }
        val streams = salesLog.streams()
        val lines = store.findAll(LINES, streams.flatMap { stream -> products.map { lineKey(it, stream) } })
        val orders = store.findAll(ORDERS, streams)
        return streams.fold(ProductSales.EMPTY) { total, stream ->
            val counted = products.mapNotNull { productId -> lines[lineKey(productId, stream)]?.let { productId to it } }.toMap()
            total + ProductSales.of(counted, orders[stream] ?: 0)
        }
    }

    /** The key of [productId]'s line in [stream] */
    private fun lineKey(productId: ProductId, stream: String) = "$productId@$stream"

    /** Every reader knows sales' events, so a record that can't be read means the log is corrupt */
    private fun eventOf(record: LogRecord<SalesIntegrationEvent>): SalesIntegrationEvent =
        record.event.getOrElse { error ->
            throw IllegalStateException("${record.log} ${record.position} can't be read: ${error.reason}")
        }

    companion object {
        /** Each product's line in each stream */
        val LINES = ValueSpec<ProductSalesLine>("product-sales")

        /** How many orders each stream has had */
        val ORDERS = ValueSpec<Int>("sales-orders")
        const val SOLD = "products-sold"

        // The sales aren't a log's copy, so their place in sales' log is kept under a name of their own
        const val PROGRESS = "product-sales"

        private val REVENUE_REFRESH = 2.seconds
    }
}
