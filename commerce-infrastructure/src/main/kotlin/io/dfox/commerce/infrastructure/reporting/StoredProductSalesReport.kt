package io.dfox.commerce.infrastructure.reporting

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.cluster.ClusterNodes
import io.dfox.commerce.infrastructure.cluster.NodeAnswer
import io.dfox.commerce.infrastructure.messaging.DeadLetterRecorder
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.Nodes
import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.messaging.PartitionOffset
import io.dfox.commerce.infrastructure.messaging.SoleOwner
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.StoreClaims
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.messaging.owns
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.infrastructure.store.ValueSpec
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.reporting.ProductSales
import io.dfox.commerce.service.reporting.ProductSalesCursor
import io.dfox.commerce.service.reporting.ProductSalesLine
import io.dfox.commerce.service.reporting.ProductSalesReport
import io.dfox.commerce.service.reporting.SalesSummary
import io.dfox.commerce.service.reporting.SoldProduct
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.seconds

/**
 * Sales kept in a store and kept up to date from sales' log by a subscription: each product's
 * line, an index of the products by units sold, the number of orders, the revenue, and how far
 * through each stream of the log they've got. An event at or before that place has been counted
 * already, so one that's delivered again is passed over, without remembering every order. An
 * event can also be in the log twice, since a translator publishes at least once, but the second
 * copy comes straight after the first among the order's events, so each stream remembers the last
 * sale or refund it counted, and passes over the same one again.
 *
 * One node counts every stream: whichever owns [counter], which is the one that sweeps. It's the
 * only writer, so it can keep each product's total and move the product along the index as it
 * sells, which no node could if each counted only its own streams. It fences each write with its
 * claim on [counter], so a node that lost it without knowing can't write over the new counter's
 * sales. Any node can read them.
 *
 * Everything is kept under a generation, so that a rebuild can build the next one beside the
 * current one while it's read and counted as before. Once the rebuild has caught up with the log,
 * it takes the lock that counting holds, counts the last few records, and makes its generation
 * the current one. The old generation is then deleted a batch at a time. Nothing is ever held
 * in memory beyond a batch of [batchSize] records.
 */
class StoredProductSalesReport(
    private val salesLog: EventLog<SalesIntegrationEvent>,
    serviceLog: ServiceLog,
    private val store: Store = InMemoryStore(),
    deadLetters: DeadLetterRecorder = DeadLetterRecorder.NONE,
    private val ownership: Ownership = SoleOwner,
    private val nodes: Nodes? = null,
    private val counter: String = PartitionOffset.streamOf(0),
    private val batchSize: Int = BATCH_SIZE
) : ProductSalesReport {
    // Held while counting, and while a rebuild switches generations, so neither sees part of the other
    private val lock = Mutex()

    // Only one rebuild runs at a time, since each would build the same generation
    private val rebuilding = Mutex()

    // The total, once read from the store, which is kept so the admin page can follow it
    private val revenue = MutableStateFlow<Money?>(null)

    /** Every stream of sales' log while this node owns [counter], and none otherwise, so that one node counts them all */
    private val counting = object : Ownership {
        override fun owned(): Map<String, Long>? {
            val owned = ownership.owned() ?: return null
            val epoch = owned[counter] ?: return emptyMap()
            return salesLog.streams().associateWith { epoch }
        }

        override suspend fun holds(stream: String, epoch: Long): Boolean = ownership.holds(counter, epoch)
    }

    val subscription = Subscription.withRecords("product-sales", salesLog, serviceLog, deadLetters, counting) { record, event ->
        lock.withLock { count(record, event) }
        Ok(Unit)
    }

    // The index and the lines are read apart, so a product that sold meanwhile can show its new figures in its old place
    override suspend fun findPage(after: ProductSalesCursor?, size: Int): Page<SoldProduct, ProductSalesCursor> {
        val generation = currentGeneration()
        val members = store.findMembers(bestSellers(generation), after?.let { memberOf(it.productId, it.unitsSold) }, size + 1)
        val products = members.map { ProductId(IndexMembers.idOf(it)) }
        val lines = store.findAll(LINES, products.map { lineKey(generation, it) })
        val sold = products.asSequence().mapNotNull { productId ->
            lines[lineKey(generation, productId)]?.let { line -> SoldProduct(productId, line.unitsSold, line.revenue) }
        }
        return Page.of(sold, size, ProductSalesCursor::of)
    }

    override suspend fun findSummary(): SalesSummary = summaryOf(currentGeneration())

    /**
     * Builds the sales again on the node that counts them, which may be another, and returns them.
     * Reads and counting carry on with the current sales until the new ones are ready.
     */
    override suspend fun rebuild(): SalesSummary {
        if (ownership.owns(counter)) {
            rebuildHere()
        }
        else {
            checkNotNull(nodes) { "Another node counts sales, but this node can't reach it" }
                .sendToOwners(listOf(counter), REBUILD_PATH)
        }
        return findSummary().also { summary -> revenue.value = summary.revenue }
    }

    /** What this report answers other nodes: rebuilding the sales, if this node still counts them */
    val requests: Map<String, suspend (ByteArray) -> NodeAnswer>
        get() = mapOf(
            REBUILD_PATH to { body ->
                if (ClusterNodes.decodeStreams(body).all { ownership.owns(it) }) {
                    rebuildHere()
                    NodeAnswer.Done()
                }
                else {
                    NodeAnswer.NotOwner
                }
            }
        )

    /** Builds the sales from sales' log if the store has none yet, as when it's new */
    suspend fun buildIfNew() {
        if (store.find(GENERATIONS, CURRENT) == null) {
            val _ = rebuild()
        }
    }

    // Most events change no product's revenue, such as a return being accepted. With other nodes
    // counting, the total is read from the store now and then too, to see what they counted.
    override fun followRevenue(): Flow<Money> =
        flow {
            if (revenue.value == null) {
                revenue.value = findSummary().revenue
            }
            if (ownership.owned() == null) {
                emitAll(revenue.filterNotNull())
            }
            else {
                emitAll(merge(revenue.filterNotNull(), storedRevenue()))
            }
        }.distinctUntilChanged()

    /** The total as the store has it, every [REVENUE_REFRESH] */
    private fun storedRevenue(): Flow<Money> =
        flow {
            while (true) {
                delay(REVENUE_REFRESH)
                emit(findSummary().revenue)
            }
        }

    /** Counts [event] into the current sales, unless they've got past [record] already */
    private suspend fun count(record: LogRecord<SalesIntegrationEvent>, event: SalesIntegrationEvent) {
        val generation = currentGeneration()
        val batch = StoreBatch(store)
        if (countInto(batch, generation, record, event)) {
            write(batch.changes())
            revenue.value = batch.find(REVENUE, generation.toString()) ?: Money.zero(Money.USD)
        }
    }

    /**
     * Builds the next generation beside the current one, switches to it, and deletes the current
     * one. A generation left by a rebuild that stopped part way, which was never switched to, is
     * deleted first.
     */
    private suspend fun rebuildHere() {
        rebuilding.withLock {
            val current = currentGeneration()
            val latest = store.find(GENERATIONS, LATEST) ?: current
            if (latest > current) {
                clear(latest)
            }
            val next = latest + 1
            write(StoreChanges().put(GENERATIONS, LATEST, next))
            catchUp(next)
            // Only what was published while it caught up is left, so counting waits a moment
            lock.withLock {
                catchUp(next)
                write(StoreChanges().put(GENERATIONS, CURRENT, next))
                revenue.value = summaryOf(next).revenue
            }
            clear(current)
        }
    }

    /**
     * Counts what sales' log holds after where [generation] has got to, up to the end the log had
     * when it began, writing a batch at a time
     */
    private suspend fun catchUp(generation: Int) {
        val after = store.findAll(POSITIONS, salesLog.streams().map { streamKey(generation, it) }).values.map(salesLog::positionOf)
        var batch = StoreBatch(store)
        var size = 0
        salesLog.readAll(after).collect { record ->
            if (countInto(batch, generation, record, eventOf(record))) {
                size += 1
            }
            if (size >= batchSize) {
                write(batch.changes())
                batch = StoreBatch(store)
                size = 0
            }
        }
        if (size > 0) {
            write(batch.changes())
        }
    }

    /**
     * Adds [event] to [generation]'s sales in [batch], unless they've got past [record] already,
     * and says whether they hadn't. Only the lines of the products it changes are read.
     */
    private suspend fun countInto(
        batch: StoreBatch,
        generation: Int,
        record: LogRecord<SalesIntegrationEvent>,
        event: SalesIntegrationEvent
    ): Boolean {
        val key = streamKey(generation, record.position.stream)
        if (batch.find(POSITIONS, key)?.let(salesLog::positionOf)?.reaches(record.position) == true) {
            return false
        }
        val countedAs = countedAs(event)
        // The same sale or refund again, straight after itself, only moves the place in the log on
        if (countedAs == null || countedAs != batch.find(LAST_COUNTED, key)) {
            add(batch, generation, event)
            countedAs?.let { batch.put(LAST_COUNTED, key, it) }
        }
        batch.put(POSITIONS, key, record.position.encoded())
        return true
    }

    /** Adds [event] to [generation]'s sales in [batch], moving each product it changes along the index */
    private suspend fun add(batch: StoreBatch, generation: Int, event: SalesIntegrationEvent) {
        val products = ProductSales.productsChangedBy(event)
        if (products.isEmpty()) {
            return
        }
        val before = products.mapNotNull { productId -> batch.find(LINES, lineKey(generation, productId))?.let { productId to it } }.toMap()
        val after = ProductSales.of(
            before,
            orders = batch.find(ORDERS, generation.toString()) ?: 0,
            revenue = batch.find(REVENUE, generation.toString()) ?: Money.zero(Money.USD)
        ).apply(event)
        after.byProduct.forEach { (productId, line) ->
            before[productId]?.let { earlier -> batch.unindex(bestSellers(generation), memberOf(productId, earlier.unitsSold)) }
            batch.index(bestSellers(generation), memberOf(productId, line.unitsSold))
            batch.put(LINES, lineKey(generation, productId), line)
        }
        batch.put(ORDERS, generation.toString(), after.orders)
        batch.put(REVENUE, generation.toString(), after.revenue)
    }

    /** Deletes everything kept for [generation], a batch of products at a time */
    private suspend fun clear(generation: Int) {
        do {
            val members = store.findMembers(bestSellers(generation), after = null, limit = batchSize)
            if (members.isNotEmpty()) {
                val changes = StoreChanges()
                members.forEach { member ->
                    changes.unindex(bestSellers(generation), member)
                        .delete(LINES, lineKey(generation, ProductId(IndexMembers.idOf(member))))
                }
                write(changes)
            }
        } while (members.size == batchSize)
        val changes = StoreChanges()
            .delete(ORDERS, generation.toString())
            .delete(REVENUE, generation.toString())
        salesLog.streams().forEach { stream ->
            changes.delete(LAST_COUNTED, streamKey(generation, stream)).delete(POSITIONS, streamKey(generation, stream))
        }
        write(changes)
    }

    /**
     * Makes [changes], fenced with this node's claim on [counter] if it shares the store
     *
     * @throws IllegalStateException if this node doesn't own [counter], or another has claimed it
     * since, since only the node that counts may write the sales
     */
    private suspend fun write(changes: StoreChanges) {
        ownership.owned()?.let { owned ->
            val epoch = owned[counter] ?: throw IllegalStateException("This node doesn't own $counter, so it doesn't count sales")
            changes.fence(StoreClaims.LOG, counter, epoch)
        }
        store.write(changes)
    }

    /** The sales being read and counted, which are generation 0 until the first rebuild */
    private suspend fun currentGeneration(): Int = store.find(GENERATIONS, CURRENT) ?: 0

    private suspend fun summaryOf(generation: Int): SalesSummary =
        SalesSummary(
            orders = store.find(ORDERS, generation.toString()) ?: 0,
            revenue = store.find(REVENUE, generation.toString()) ?: Money.zero(Money.USD)
        )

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

    /** Every reader knows sales' events, so a record that can't be read means the log is corrupt */
    private fun eventOf(record: LogRecord<SalesIntegrationEvent>): SalesIntegrationEvent =
        record.event.getOrElse { error ->
            throw IllegalStateException("${record.log} ${record.position} can't be read: ${error.reason}")
        }

    companion object {
        /** Each product's line in each generation */
        val LINES = ValueSpec<ProductSalesLine>("product-sales")

        /** How many orders each generation has counted */
        val ORDERS = ValueSpec<Int>("sales-orders")

        /** The revenue each generation has counted, less refunds */
        val REVENUE = ValueSpec<Money>("sales-revenue")

        /** The last sale or refund each generation counted in each stream, as [countedAs] names it */
        val LAST_COUNTED = ValueSpec<String>("sales-last-counted")

        /** Where each generation has got to in each stream of sales' log */
        val POSITIONS = ValueSpec<String>("sales-positions")

        /** The generation being read and counted, under [CURRENT], and the latest a rebuild began, under [LATEST] */
        val GENERATIONS = ValueSpec<Int>("sales-generations")

        const val CURRENT = "current"
        const val LATEST = "latest"

        /** How many records a rebuild counts before writing them, and how many products it deletes at once */
        const val BATCH_SIZE = 100

        private val REVENUE_REFRESH = 2.seconds

        private const val REBUILD_PATH = "rebuild/product-sales"

        /** The index of [generation]'s products, by units sold, the most first */
        fun bestSellers(generation: Int) = "products-by-units-sold:$generation"

        private fun lineKey(generation: Int, productId: ProductId) = "$generation/$productId"

        private fun streamKey(generation: Int, stream: String) = "$generation/$stream"

        private fun memberOf(productId: ProductId, unitsSold: Int) = IndexMembers.largestFirst(unitsSold.toLong(), productId.value)
    }
}
