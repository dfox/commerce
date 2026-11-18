package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.getOrThrow
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.avro.AvroCodec
import io.dfox.commerce.infrastructure.avro.SalesAvro
import io.dfox.commerce.infrastructure.messaging.EventConsumer
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.product.ProductSalesTopology
import io.dfox.commerce.infrastructure.messaging.kafka.reporting.ReportReads
import io.dfox.commerce.service.reporting.ProductSalesCursor
import io.dfox.commerce.service.reporting.ProductSalesReport
import io.dfox.commerce.service.reporting.SalesSummary
import io.dfox.commerce.service.reporting.SoldProduct
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import org.apache.kafka.streams.StreamsConfig
import org.apache.kafka.streams.TopologyTestDriver
import org.apache.kafka.streams.state.Stores
import org.apache.kafka.streams.test.TestRecord
import java.util.Properties
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The sales report's topology run in-process with Kafka Streams' test driver, as a test reads the
 * report a node keeps on Kafka Streams. Before each read it takes in every sale [sales] holds that
 * it hasn't, through a consumer of its own, which leaves out what a reader of the log never sees,
 * so a read straight after a sale is published counts it. A rebuild starts the topology again,
 * empty, and reads [sales] from the start.
 */
internal class DrivenProductSalesReport(private val sales: EventLog<SalesIntegrationEvent>) : ProductSalesReport, AutoCloseable {

    // A read takes the log in, so reads and rebuilds take turns
    private val reading = Mutex()

    private var generation = 0

    private var driver = drive()

    private var consumer = consumerOf(generation)

    private fun drive() =
        TopologyTestDriver(
            ProductSalesTopology.build(SALES, REPORT, Stores::inMemoryKeyValueStore),
            Properties().apply {
                put(StreamsConfig.APPLICATION_ID_CONFIG, "driven-product-sales")
                put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "driven:9092")
                put(StreamsConfig.STATE_DIR_CONFIG, createTempDirectory("driven-product-sales").toString())
            }
        )

    private fun consumerOf(generation: Int): EventConsumer<SalesIntegrationEvent> = sales.consumer("driven-product-sales-$generation")

    override suspend fun findPage(after: ProductSalesCursor?, size: Int): Page<SoldProduct, ProductSalesCursor> =
        caughtUp { ReportReads.findPage(driver.getKeyValueStore(ProductSalesTopology.REPORT_STORE), after, size) }

    override suspend fun findSummary(): SalesSummary = caughtUp { ReportReads.summaryOf(driver.getKeyValueStore(
        ProductSalesTopology.REPORT_STORE)) }

    override suspend fun rebuild(): SalesSummary {
        reading.withLock {
            driver.close()
            generation += 1
            driver = drive()
            consumer = consumerOf(generation)
        }
        return findSummary()
    }

    override fun followRevenue(): Flow<Money> =
        flow {
            while (true) {
                emit(findSummary().revenue)
                delay(REVENUE_REFRESH)
            }
        }.distinctUntilChanged()

    /** [read] once every sale the log holds now has been taken in */
    private suspend fun <T> caughtUp(read: () -> T): T =
        reading.withLock {
            val input = driver.createInputTopic(SALES, StringSerializer(), ByteArraySerializer())
            val deadline = System.nanoTime() + CATCH_UP_LIMIT.inWholeNanoseconds
            while (consumer.progress().backlog > 0) {
                if (System.nanoTime() > deadline) {
                    throw IllegalStateException("Waited $CATCH_UP_LIMIT for the sales report to take sales' log in")
                }
                consumer.poll(max = BATCH, wait = POLL_WAIT).flatten().forEach { record ->
                    val event = record.event.getOrThrow { error -> IllegalStateException("A sale can't be read: ${error.reason}") }
                    val avro = SalesAvro.toAvro(event)
                    val headers = RecordHeaders().add(TYPE_HEADER, AvroCodec.typeOf(avro).toByteArray())
                    input.pipeInput(TestRecord(event.key, AvroCodec.encode(avro), headers))
                    consumer.acknowledge(record)
                }
                takeInReport()
            }
            read()
        }

    /** Reads what the topology wrote to the report into the copy every node keeps, deleting a key where it wrote nothing */
    private fun takeInReport() {
        val copy = driver.createInputTopic<String, ByteArray?>(REPORT, StringSerializer(), ByteArraySerializer())
        driver.createOutputTopic<String, ByteArray?>(REPORT, StringDeserializer(), ByteArrayDeserializer()).readRecordsToList().forEach { record ->
            copy.pipeInput(record.key(), record.value())
        }
    }

    // The consumers are the log's, which closes them
    override fun close() = driver.close()

    private companion object {
        const val SALES = "sales"
        const val REPORT = "product-sales-report"
        const val BATCH = 500
        val POLL_WAIT = 100.milliseconds
        val REVENUE_REFRESH = 100.milliseconds
        val CATCH_UP_LIMIT = 30.seconds
    }
}
