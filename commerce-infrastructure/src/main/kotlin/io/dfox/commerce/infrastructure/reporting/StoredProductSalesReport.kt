package io.dfox.commerce.infrastructure.reporting

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.cluster.ClusterNodes
import io.dfox.commerce.infrastructure.cluster.NodeAnswer
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.LogPosition
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.DeadLetterRecorder
import io.dfox.commerce.infrastructure.messaging.Nodes
import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.messaging.owns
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
 * passed over, without remembering every order. An event can also be in the log twice, since a
 * translator publishes at least once, but the second copy comes straight after the first among
 * the order's events, so each stream remembers the last sale or refund it counted, and passes
 * over the same one again. A rebuild reads the log again and can overlap the
 * subscription, so the lock keeps each change whole.
 *
 * Each stream of the log is counted on its own, under keys of its own, and the streams are added
 * up when the sales are read. A sale and its refunds have the same key, so they're in the same
 * stream. Nodes that share the store each count the streams they handle, and never write the
 * same value. A rebuild works the same way: each node rebuilds the streams it owns, and is asked
 * through [nodes] to do so by whichever node the rebuild was asked of.
 */
class StoredProductSalesReport(
    private val salesLog: EventLog<SalesIntegrationEvent>,
    serviceLog: ServiceLog,
    private val store: Store = InMemoryStore(),
    deadLetters: DeadLetterRecorder = DeadLetterRecorder.NONE,
    private val ownership: Ownership = SoleOwner,
    private val nodes: Nodes? = null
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

    // Each stream is rebuilt by its owner, under the same lock as its counting, so a sale counted
    // meanwhile is either read by the rebuild or passed over by it, never written over
    override suspend fun rebuild(): ProductSales {
        val streams = salesLog.streams()
        val others = streams.filterNot { ownership.owns(it) }
        rebuild(streams - others.toSet())
        if (others.isNotEmpty()) {
            checkNotNull(nodes) { "Another node owns sales' streams $others, but this node can't reach it" }
                .sendToOwners(others, REBUILD_PATH)
        }
        return lock.withLock {
            load().also { sales -> revenue.value = sales.revenue }
        }
    }

    /**
     * What this report answers other nodes: rebuilding the streams it owns. One it has lost is
     * answered as such, so the request goes to the stream's new owner.
     */
    val requests: Map<String, suspend (ByteArray) -> NodeAnswer>
        get() = mapOf(
            REBUILD_PATH to { body ->
                val streams = ClusterNodes.decodeStreams(body)
                if (streams.all { ownership.owns(it) }) {
                    rebuild(streams)
                    NodeAnswer.Done()
                }
                else {
                    NodeAnswer.NotOwner
                }
            }
        )

    /**
     * Builds [streams]' sales again from sales' log and writes them over what the store has. A
     * product is left among those sold even if it no longer is, since other streams may have sold
     * it, and a read passes over a product with no lines.
     */
    private suspend fun rebuild(streams: Collection<String>) {
        if (streams.isEmpty()) {
            return
        }
        lock.withLock {
            val positions = mutableMapOf<String, LogPosition>()
            val byStream = streams.associateWithTo(mutableMapOf()) { ProductSales.EMPTY }
            val lastCounted = mutableMapOf<String, String>()
            salesLog.readAll(streams = { it in byStream }).collect { record ->
                val stream = record.position.stream
                val event = eventOf(record)
                val countedAs = countedAs(event)
                positions[stream] = record.position
                if (countedAs == null || countedAs != lastCounted[stream]) {
                    byStream[stream] = byStream.getValue(stream).apply(event)
                    countedAs?.let { lastCounted[stream] = it }
                }
            }
            val changes = StoreChanges()
            streams.forEach { stream ->
                val counted = lastCounted[stream]
                if (counted == null) {
                    changes.delete(LAST_COUNTED, stream)
                }
                else {
                    changes.put(LAST_COUNTED, stream, counted)
                }
            }
            // Products are never deleted, so this is never more than the catalog
            store.findMembers(SOLD, after = null, limit = Int.MAX_VALUE)
                .map { key -> ProductId(Uuid.parse(key)) }
                .forEach { productId ->
                    byStream.forEach { (stream, counted) ->
                        if (productId !in counted.byProduct) {
                            changes.delete(LINES, lineKey(productId, stream))
                        }
                    }
                }
            val known = reached ?: store.findPositions(PROGRESS).mapValues { (_, encoded) -> salesLog.positionOf(encoded) }
            write(changes, byStream, positions, known = known - streams.toSet())
        }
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
        val stream = record.position.stream
        val countedAs = countedAs(event)
        if (countedAs != null && countedAs == store.find(LAST_COUNTED, stream)) {
            // The same sale or refund again, so only the place in the log moves on
            write(StoreChanges(), emptyMap(), mapOf(stream to record.position), known = positions)
            return
        }
        val total = revenue.value ?: load().revenue
        val products = ProductSales.productsChangedBy(event)
        val found = store.findAll(LINES, products.map { lineKey(it, stream) })
        val before = ProductSales.of(
            products.mapNotNull { productId -> found[lineKey(productId, stream)]?.let { productId to it } }.toMap(),
            store.find(ORDERS, stream) ?: 0
        )
        val after = before.apply(event)
        val changes = StoreChanges()
        countedAs?.let { changes.put(LAST_COUNTED, stream, it) }
        // Only this stream's place is written, since another node may be counting the others
        write(changes, mapOf(stream to after), mapOf(stream to record.position), known = positions)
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

    /**
     * The sale or refund that [event] counts, which is never counted twice in a row, or null if it
     * changes no sales
     */
    private fun countedAs(event: SalesIntegrationEvent): String? =
        when (event) {
            is SaleRecorded -> "sale ${event.orderId}"
            is RefundIssued -> "refund ${event.returnId}"
            is CheckoutPaid, is ReturnAccepted, is RefundRequested -> null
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

        /** The last sale or refund each stream counted, as [countedAs] names it */
        val LAST_COUNTED = ValueSpec<String>("sales-last-counted")
        const val SOLD = "products-sold"

        // The sales aren't a log's copy, so their place in sales' log is kept under a name of their own
        const val PROGRESS = "product-sales"

        private val REVENUE_REFRESH = 2.seconds

        private const val REBUILD_PATH = "rebuild/product-sales"
    }
}
