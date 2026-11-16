package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.avro.AvroCodec
import io.dfox.commerce.infrastructure.avro.SalesAvro
import io.dfox.commerce.infrastructure.avro.StoredMoneyAvro
import io.dfox.commerce.infrastructure.avro.StoredProductSalesLineAvro
import io.dfox.commerce.infrastructure.messaging.StreamEpoch
import io.dfox.commerce.service.reporting.ProductSales
import io.dfox.commerce.service.reporting.ProductSalesLine
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.serialization.Serdes
import org.apache.kafka.common.utils.Bytes
import org.apache.kafka.streams.StreamsBuilder
import org.apache.kafka.streams.Topology
import org.apache.kafka.streams.kstream.Consumed
import org.apache.kafka.streams.kstream.Materialized
import org.apache.kafka.streams.kstream.Produced
import org.apache.kafka.streams.kstream.Repartitioned
import org.apache.kafka.streams.processor.api.Processor
import org.apache.kafka.streams.processor.api.ProcessorContext
import org.apache.kafka.streams.processor.api.ProcessorSupplier
import org.apache.kafka.streams.processor.api.Record
import org.apache.kafka.streams.state.KeyValueStore
import org.apache.kafka.streams.state.Stores

/**
 * The sales report as a Kafka Streams topology. Each partition of sales' log goes through
 * [Admit], which leaves out what a reader of the log never sees: claim markers, records a claim
 * fenced off, and a sale published twice in a row, since translators publish at least once. Every
 * record goes on to a topic of one partition, so that one task counts every sale with [ProductSales],
 * since the totals and the order of the best sellers span them all. A record that changes nothing
 * goes on without its value, so that [Count] still writes how far through each partition of sales'
 * log the report has got, which is how a rebuild knows it has caught up. [Count] keeps its state in
 * stores that Kafka backs up, and writes each change to [reportTopic]. Every node reads that topic
 * into [REPORT_STORE], so any node can answer a read without asking another.
 *
 * Streams commits each task's place in its input, its stores and what it wrote together, in one
 * transaction, so nothing is counted twice and a node that lost a task can't write over the one
 * that has it. That's what the store-based report does by hand with positions and fencing.
 */
internal object ProductSalesTopology {
    /** Where every node reads the report, as keyed by [ReportKeys] */
    const val REPORT_STORE = "product-sales-report"

    // Each partition's latest claim, and the last sale or refund it let through
    private const val EPOCHS = "sales-epochs"
    private const val LAST_COUNTED = "sales-last-counted"

    // Each product's line, and the orders and revenue, as the counting task keeps them
    private const val LINES = "sales-lines"
    private const val TOTALS = "sales-totals"

    // Everything is counted by one task, so it all goes under one key
    private const val COUNTED_KEY = "sales"

    // Which partition and offset of sales' log a record came from, as "partition:offset"
    private const val POSITION_HEADER = "commerce.sales-position"

    fun build(salesTopic: String, reportTopic: String): Topology {
        val builder = StreamsBuilder()
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(EPOCHS), Serdes.Integer(), Serdes.Long()))
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(LAST_COUNTED), Serdes.Integer(), Serdes.String()))
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(LINES), Serdes.String(), Serdes.ByteArray()))
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(TOTALS), Serdes.String(), Serdes.ByteArray()))

        builder.stream(salesTopic, Consumed.with(Serdes.String(), Serdes.ByteArray()))
            .process(ProcessorSupplier { Admit() }, EPOCHS, LAST_COUNTED)
            .repartition(Repartitioned.with(Serdes.String(), Serdes.ByteArray()).withName("counted").withNumberOfPartitions(1))
            .process(ProcessorSupplier { Count() }, LINES, TOTALS)
            .to(reportTopic, Produced.with(Serdes.String(), Serdes.ByteArray()))

        val _ = builder.globalTable(
            reportTopic,
            Consumed.with(Serdes.String(), Serdes.ByteArray()),
            Materialized.`as`<String, ByteArray, KeyValueStore<Bytes, ByteArray>>(REPORT_STORE)
        )
        return builder.build()
    }

    /**
     * Passes on each record of a partition of sales' log, keyed so that one task counts them all,
     * with its value only if it changes the sales, once, as a reader of the log would see it
     */
    private class Admit : Processor<String, ByteArray, String, ByteArray> {
        private lateinit var context: ProcessorContext<String, ByteArray>
        private lateinit var epochs: KeyValueStore<Int, Long>
        private lateinit var lastCounted: KeyValueStore<Int, String>

        override fun init(context: ProcessorContext<String, ByteArray>) {
            this.context = context
            epochs = context.getStateStore(EPOCHS)
            lastCounted = context.getStateStore(LAST_COUNTED)
        }

        override fun process(record: Record<String, ByteArray>) {
            val metadata = context.recordMetadata().orElseThrow { IllegalStateException("A record of sales' log has no partition") }
            val partition = metadata.partition()
            val counted = if (counts(record, partition)) record else record.withValue(null).withHeaders(RecordHeaders())
            val _ = counted.headers().add(POSITION_HEADER, "$partition:${metadata.offset()}".toByteArray())
            context.forward(counted.withKey(COUNTED_KEY))
        }

        /** Whether [record], from [partition], counts as a change to the sales, taking in its claim or epoch */
        private fun counts(record: Record<String, ByteArray>, partition: Int): Boolean {
            val epoch = StreamEpoch(epochs.get(partition) ?: 0L)
            val claimed = claimIn(record.headers())
            val admitted = if (claimed != null) {
                epoch.claim(claimed)
                false
            }
            else {
                epoch.admits(epochIn(record.headers()))
            }
            epochs.put(partition, epoch.epoch)
            if (!admitted) {
                return false
            }
            // The same sale or refund again, straight after itself, was published twice
            val countedAs = countedAs(eventOf(record)) ?: return false
            if (lastCounted.get(partition) == countedAs) {
                return false
            }
            lastCounted.put(partition, countedAs)
            return true
        }
    }

    /**
     * Counts each sale and refund into the stores, and writes what it changed to the report, and
     * how far through sales' log the report has got
     */
    private class Count : Processor<String, ByteArray, String, ByteArray> {
        private lateinit var context: ProcessorContext<String, ByteArray>
        private lateinit var lines: KeyValueStore<String, ByteArray>
        private lateinit var totals: KeyValueStore<String, ByteArray>

        override fun init(context: ProcessorContext<String, ByteArray>) {
            this.context = context
            lines = context.getStateStore(LINES)
            totals = context.getStateStore(TOTALS)
        }

        override fun process(record: Record<String, ByteArray>) {
            if (record.value() != null) {
                count(record)
            }
            val position = record.headers().lastHeader(POSITION_HEADER)?.value()?.let { String(it) }
                ?: throw IllegalStateException("A counted record doesn't say where it came from")
            val (partition, offset) = position.split(":")
            write(record, ReportKeys.positionOf(partition.toInt()), offset.toByteArray())
        }

        private fun count(record: Record<String, ByteArray>) {
            val event = eventOf(record)
            val before = ProductSales.productsChangedBy(event)
                .mapNotNull { productId -> lines.get(productId.toString())?.let { productId to lineOf(it) } }
                .toMap()
            val after = ProductSales.of(
                before,
                orders = totals.get(ReportKeys.ORDERS)?.let { String(it).toInt() } ?: 0,
                revenue = totals.get(ReportKeys.REVENUE)?.let(::moneyOf) ?: Money.zero(Money.USD)
            ).apply(event)

            after.byProduct.forEach { (productId, line) ->
                val encoded = StoredProductSalesLineAvro.encode(line)
                lines.put(productId.toString(), encoded)
                before[productId]?.let { earlier -> write(record, ReportKeys.rankOf(productId, earlier.unitsSold), null) }
                write(record, ReportKeys.rankOf(productId, line.unitsSold), productId.toString().toByteArray())
                write(record, ReportKeys.lineOf(productId), encoded)
            }
            val orders = after.orders.toString().toByteArray()
            val revenue = StoredMoneyAvro.encode(after.revenue)
            totals.put(ReportKeys.ORDERS, orders)
            totals.put(ReportKeys.REVENUE, revenue)
            write(record, ReportKeys.ORDERS, orders)
            write(record, ReportKeys.REVENUE, revenue)
        }

        /** Writes [value] under [key] to the report, or deletes [key] if it's null */
        private fun write(record: Record<String, ByteArray>, key: String, value: ByteArray?) =
            context.forward(Record(key, value, record.timestamp()))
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

    /** Every reader knows sales' events, so a record that can't be read means the log is corrupt */
    private fun eventOf(record: Record<String, ByteArray>): SalesIntegrationEvent {
        val type = typeIn(record.headers()) ?: throw IllegalStateException("A record of sales' log has no type")
        return AvroCodec.decode(type, record.value())
            .andThen(SalesAvro::fromAvro)
            .getOrElse { error -> throw IllegalStateException("A record of sales' log can't be read: ${error.reason}") }
    }

    /** The report wrote every value, so one that can't be read means it's corrupt */
    fun lineOf(bytes: ByteArray): ProductSalesLine =
        StoredProductSalesLineAvro.decode(bytes).getOrElse { error -> throw IllegalStateException("A product's sales can't be read: ${error.reason}") }

    fun moneyOf(bytes: ByteArray): Money =
        StoredMoneyAvro.decode(bytes).getOrElse { error -> throw IllegalStateException("The revenue can't be read: ${error.reason}") }
}
