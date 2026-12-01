package io.dfox.commerce.infrastructure.messaging.kafka.catalog.product

import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrThrow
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
import io.dfox.commerce.infrastructure.messaging.kafka.reporting.ReportKeys
import io.dfox.commerce.infrastructure.messaging.kafka.typeIn
import io.dfox.commerce.service.reporting.ProductSales
import io.dfox.commerce.service.reporting.ProductSalesLine
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.serialization.Serdes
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
import org.apache.kafka.streams.state.KeyValueBytesStoreSupplier
import org.apache.kafka.streams.state.KeyValueStore
import org.apache.kafka.streams.state.Stores

/**
 * The sales report as a Kafka Streams topology. Each partition of sales' log goes through
 * [Admit], which leaves out what changes no sales. A sale is published once, in the transaction
 * that saves the order it's from, so nothing else needs leaving out. Every record goes on to a
 * topic of one partition, so that one task counts every sale with [ProductSales], since the totals
 * and the order of the best sellers span them all. A record that changes nothing
 * goes on without its value, so that [Count] still writes how far through each partition of sales'
 * log the report has got, which is how a rebuild knows it has caught up. [Count] keeps its state in
 * stores that Kafka backs up, and writes each change to the report topic [build] is given. Every
 * node reads that topic into [REPORT_STORE], so any node can answer a read without asking another.
 *
 * Streams commits each task's place in its input, its stores and what it wrote together, in one
 * transaction, so nothing is counted twice and a node that lost a task can't write over the one
 * that has it.
 */
internal object ProductSalesTopology {
    /** Where every node reads the report, as keyed by [ReportKeys] */
    const val REPORT_STORE = "product-sales-report"

    /** The store where the counting task keeps each product's line */
    private const val LINES = "sales-lines"
    /** The store where the counting task keeps the orders and revenue */
    private const val TOTALS = "sales-totals"

    /** The key everything is counted under, since one task counts it all */
    private const val COUNTED_KEY = "sales"

    /** The header naming which partition and offset of sales' log a record came from, as "partition:offset" */
    private const val POSITION_HEADER = "commerce.sales-position"

    /**
     * Builds the topology.
     *
     * @param salesTopic sales' log, on the broker
     * @param reportTopic the topic the report is written to, on the broker
     * @param stores makes each store, on disk, as a node keeps them, unless a test says otherwise
     * @return the topology
     */
    fun build(
        salesTopic: String,
        reportTopic: String,
        stores: (String) -> KeyValueBytesStoreSupplier = Stores::persistentKeyValueStore
    ): Topology {
        val builder = StreamsBuilder()
        builder.addStateStore(Stores.keyValueStoreBuilder(stores(LINES), Serdes.String(), Serdes.ByteArray()))
        builder.addStateStore(Stores.keyValueStoreBuilder(stores(TOTALS), Serdes.String(), Serdes.ByteArray()))

        builder.stream(salesTopic, Consumed.with(Serdes.String(), Serdes.ByteArray()))
            .process(ProcessorSupplier { Admit() })
            .repartition(Repartitioned.with(Serdes.String(), Serdes.ByteArray()).withName("counted").withNumberOfPartitions(1))
            .process(ProcessorSupplier { Count() }, LINES, TOTALS)
            .to(reportTopic, Produced.with(Serdes.String(), Serdes.ByteArray()))

        val _ = builder.globalTable(
            reportTopic,
            Consumed.with(Serdes.String(), Serdes.ByteArray()),
            Materialized.`as`<String, ByteArray>(stores(REPORT_STORE))
        )
        return builder.build()
    }

    /**
     * Passes on each record of a partition of sales' log, keyed so that one task counts them all,
     * with its value only if it changes the sales
     */
    private class Admit : Processor<String, ByteArray, String, ByteArray> {
        private lateinit var context: ProcessorContext<String, ByteArray>

        override fun init(context: ProcessorContext<String, ByteArray>) {
            this.context = context
        }

        override fun process(record: Record<String, ByteArray>) {
            val metadata = context.recordMetadata().orElseThrow { IllegalStateException("A record of sales' log has no partition") }
            val partition = metadata.partition()
            val counted = if (changesSales(eventOf(record))) record else record.withValue(null).withHeaders(RecordHeaders())
            val _ = counted.headers().add(POSITION_HEADER, "$partition:${metadata.offset()}".toByteArray())
            context.forward(counted.withKey(COUNTED_KEY))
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

        /** Counts [record]'s sale or refund, and writes each line and total it changed to the report */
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

    /** Whether [event] is a sale or a refund, which are what the report counts */
    private fun changesSales(event: SalesIntegrationEvent): Boolean =
        when (event) {
            is SaleRecorded, is RefundIssued -> true
            is CheckoutPaid, is ReturnAccepted, is RefundRequested -> false
        }

    /** Every reader knows sales' events, so a record that can't be read means the log is corrupt */
    private fun eventOf(record: Record<String, ByteArray>): SalesIntegrationEvent {
        val type = typeIn(record.headers()) ?: throw IllegalStateException("A record of sales' log has no type")
        return AvroCodec.decode(type, record.value())
            .andThen(SalesAvro::fromAvro)
            .getOrThrow { error -> IllegalStateException("A record of sales' log can't be read: ${error.reason}") }
    }

    /**
     * Reads a product's line from the report.
     *
     * @param bytes the line
     * @return the line
     * @throws IllegalStateException if it can't be read, which means the report is corrupt, since it
     * wrote every value
     */
    fun lineOf(bytes: ByteArray): ProductSalesLine =
        StoredProductSalesLineAvro.decode(bytes).getOrThrow { error -> IllegalStateException("A product's sales can't be read: ${error.reason}") }

    /**
     * Reads the revenue from the report.
     *
     * @param bytes the revenue
     * @return the amount
     * @throws IllegalStateException if it can't be read, which means the report is corrupt
     */
    fun moneyOf(bytes: ByteArray): Money =
        StoredMoneyAvro.decode(bytes).getOrThrow { error -> IllegalStateException("The revenue can't be read: ${error.reason}") }
}
