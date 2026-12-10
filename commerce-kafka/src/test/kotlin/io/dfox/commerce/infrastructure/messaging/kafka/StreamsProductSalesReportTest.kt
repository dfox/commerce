package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.service.reporting.SalesSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.ByteArraySerializer
import java.time.Duration
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlin.test.assertFailsWith
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The sales report on Kafka Streams, on a real broker, as each node runs it */
class StreamsProductSalesReportTest {

    private val logs = TestLogs()
    private val sales = logs.log(TopicSpecs.sales)
    private val reports = mutableListOf<StreamsProductSalesReport>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val productA = ProductId.random()
    private val productB = ProductId.random()

    @AfterTest
    fun close() {
        scope.cancel()
        reports.forEach { it.close() }
        logs.close()
    }

    /** A node's report, started, with stores of its own */
    private suspend fun report(): StreamsProductSalesReport =
        StreamsProductSalesReport(logs.config, createTempDirectory("product-sales-report-test"), waitLimit = 1.minutes)
            .also { report ->
                reports.add(report)
                val _ = report.start(scope)
            }

    private fun sale(quantity: Int, productId: ProductId): SaleRecorded {
        val total = Money.usd(1000L * quantity).unwrap()
        return SaleRecorded(OrderId.random(), lines = listOf(SalesLine(productId, quantity, total)), total)
    }

    /** Waits until [check] holds, since the report catches up a moment after sales are published */
    private suspend fun eventually(check: suspend () -> Boolean) =
        withTimeout(1.minutes) {
            while (!check()) {
                delay(100.milliseconds)
            }
        }

    /**
     * Writes every record in sales' log again, each in a transaction, as the aggregates write sales,
     * so each partition that had one ends with the marker that commits it, which no reader sees
     */
    private fun writeSalesAgainInTransactions() {
        val topic = logs.config.prefix + TopicSpecs.sales.name
        val records = KafkaConsumer(
            mapOf(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to logs.config.bootstrapServers),
            ByteArrayDeserializer(),
            ByteArrayDeserializer()
        ).use { consumer ->
            val partitions = consumer.partitionsFor(topic).map { TopicPartition(topic, it.partition()) }
            consumer.assign(partitions)
            consumer.seekToBeginning(partitions)
            val ends = consumer.endOffsets(partitions)
            buildList {
                while (partitions.any { consumer.position(it) < ends.getValue(it) }) {
                    addAll(consumer.poll(Duration.ofSeconds(1)))
                }
            }
        }
        KafkaProducer(
            mapOf(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG to logs.config.bootstrapServers,
                ProducerConfig.TRANSACTIONAL_ID_CONFIG to "sales-test-${UUID.randomUUID()}"
            ),
            ByteArraySerializer(),
            ByteArraySerializer()
        ).use { producer ->
            producer.initTransactions()
            records.forEach { record ->
                producer.beginTransaction()
                val _ = producer.send(ProducerRecord(topic, record.partition(), record.key(), record.value(), record.headers()))
                producer.commitTransaction()
            }
        }
    }

    private suspend fun StreamsProductSalesReport.bestSellers(): List<Pair<ProductId, Int>> =
        findPage(after = null, size = 50).items.map { it.productId to it.unitsSold }

    @Test
    fun `counts what sales publishes best seller first`() = runBlocking {
        val big = sale(5, productA)
        val _ = sales.publish(big)
        val _ = sales.publish(sale(2, productB))
        val report = report()

        eventually { report.bestSellers() == listOf(productA to 5, productB to 2) }
        val _ = sales.publish(RefundIssued(big.orderId, ReturnId.random(), lines = big.lines, amount = big.total))

        eventually { report.bestSellers() == listOf(productB to 2, productA to 0) }
        assertEquals(SalesSummary(orders = 2, revenue = Money.usd(2000).unwrap()), report.findSummary())
        assertEquals(Money.usd(2000).unwrap(), withTimeout(5.seconds) { report.followRevenue().first() })
    }

    @Test
    fun `a page starts after the cursor it was given`() = runBlocking {
        val _ = sales.publish(sale(3, productA))
        val _ = sales.publish(sale(1, productB))
        val report = report()
        eventually { report.findSummary().orders == 2 }

        val first = report.findPage(after = null, size = 1)
        val second = report.findPage(first.next, size = 1)

        assertEquals(listOf(productA), first.items.map { it.productId })
        assertEquals(listOf(productB), second.items.map { it.productId })
        assertEquals(null, second.next)
    }

    @Test
    fun `a rebuild finishes when sales were written in transactions, whose markers end each partition`() = runBlocking {
        val _ = sales.publish(sale(2, productA))
        writeSalesAgainInTransactions()
        val report = report()
        eventually { report.findSummary().orders == 2 }

        assertEquals(SalesSummary(orders = 2, revenue = Money.usd(4000).unwrap()), report.rebuild())
        assertEquals(1, report.generationNumber)
    }

    @Test
    fun `a rebuild gives the same sales under a new generation that another node moves to`() = runBlocking {
        val _ = sales.publish(sale(2, productA))
        val first = report()
        val second = report()
        eventually { first.findSummary().orders == 1 }

        val rebuilt = first.rebuild()

        assertEquals(SalesSummary(orders = 1, revenue = Money.usd(2000).unwrap()), rebuilt)
        assertEquals(1, first.generationNumber)
        eventually { second.generationNumber == 1 }
        val _ = sales.publish(sale(1, productB))
        eventually { second.bestSellers() == listOf(productA to 2, productB to 1) }
    }

    @Test
    fun `the revenue is followed as it changes`() = runBlocking {
        val report = report()
        val revenues = async { withTimeout(1.minutes) { report.followRevenue().take(2).toList() } }

        val _ = sales.publish(sale(2, productA))

        assertEquals(listOf(Money.usd(0).unwrap(), Money.usd(2000).unwrap()), revenues.await())
    }

    @Test
    fun `a report read before it starts is a bug`() = runBlocking {
        val report = StreamsProductSalesReport(logs.config, createTempDirectory("product-sales-report-test"), waitLimit = 1.minutes)
        reports.add(report)

        val error = assertFailsWith<IllegalStateException> { report.findSummary() }

        assertEquals("The sales report hasn't started", error.message)
    }
}
