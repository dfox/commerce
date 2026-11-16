package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.infrastructure.avro.AvroCodec
import io.dfox.commerce.infrastructure.avro.SalesAvro
import io.dfox.commerce.service.reporting.ProductSalesLine
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.serialization.Serdes
import org.apache.kafka.streams.TestInputTopic
import org.apache.kafka.streams.TopologyTestDriver
import org.apache.kafka.streams.test.TestRecord
import java.util.Properties
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The sales report's topology, run without a broker. Its report is read from what it writes,
 * deleting a key where it writes nothing, as the store every node reads does.
 */
class ProductSalesTopologyTest {

    private val driver = TopologyTestDriver(
        ProductSalesTopology.build(SALES, REPORT),
        Properties().apply {
            setProperty("application.id", "product-sales-test")
            // Tests run side by side, and each needs a state directory of its own
            setProperty("state.dir", createTempDirectory("product-sales-test").toString())
        }
    )

    @AfterTest
    fun close() = driver.close()

    private val sales: TestInputTopic<String, ByteArray> =
        driver.createInputTopic(SALES, Serdes.String().serializer(), Serdes.ByteArray().serializer())

    private val written = driver.createOutputTopic(REPORT, Serdes.String().deserializer(), Serdes.ByteArray().deserializer())

    private val report = mutableMapOf<String, ByteArray>()

    private val productA = ProductId.random()
    private val productB = ProductId.random()

    /** The report as it stands, once what's been written since is taken in */
    private fun report(): Map<String, ByteArray> {
        written.readRecordsToList().forEach { record ->
            if (record.value() == null) {
                val _ = report.remove(record.key())
            }
            else {
                report[record.key()] = record.value()
            }
        }
        return report
    }

    private fun lineOf(productId: ProductId): ProductSalesLine? = report()[ReportKeys.lineOf(productId)]?.let(ProductSalesTopology::lineOf)

    private fun orders(): Int? = report()[ReportKeys.ORDERS]?.let { String(it).toInt() }

    /** The products among the best sellers, the best first */
    private fun bestSellers(): List<ProductId> =
        report().keys.filter { it.startsWith(ReportKeys.FIRST_RANK) }.sorted().map(ReportKeys::productOf)

    private fun sale(quantity: Int, productId: ProductId): SaleRecorded {
        val total = Money.usd(1000L * quantity).unwrap()
        return SaleRecorded(OrderId.random(), lines = listOf(SalesLine(productId, quantity, total)), total)
    }

    /** As a translator publishes [event], written with [epoch] */
    private fun publish(event: SalesIntegrationEvent, epoch: Long = 0) {
        val avro = SalesAvro.toAvro(event)
        val headers = RecordHeaders()
            .add(TYPE_HEADER, AvroCodec.typeOf(avro).toByteArray())
            .add(EPOCH_HEADER, epoch.toString().toByteArray())
        sales.pipeInput(TestRecord(event.key, AvroCodec.encode(avro), headers))
    }

    /** As a node that takes the partition over writes before anything else */
    private fun claim(epoch: Long) {
        val headers = RecordHeaders().add(CLAIM_HEADER, epoch.toString().toByteArray())
        sales.pipeInput(TestRecord(null, ByteArray(0), headers))
    }

    @Test
    fun testCountsEachProductsSalesAndTheOrders() {
        publish(sale(2, productA))
        publish(sale(3, productA))
        publish(sale(1, productB))

        assertEquals(ProductSalesLine(5, Money.usd(5000).unwrap()), lineOf(productA))
        assertEquals(ProductSalesLine(1, Money.usd(1000).unwrap()), lineOf(productB))
        assertEquals(3, orders())
        assertEquals(Money.usd(6000).unwrap(), report()[ReportKeys.REVENUE]?.let(ProductSalesTopology::moneyOf))
    }

    @Test
    fun testListsTheBestSellerFirstAndMovesAProductDownWhenItsSaleIsRefunded() {
        val big = sale(5, productA)
        publish(big)
        publish(sale(2, productB))
        assertEquals(listOf(productA, productB), bestSellers())

        publish(RefundIssued(big.orderId, ReturnId.random(), lines = big.lines, amount = big.total))

        assertEquals(listOf(productB, productA), bestSellers())
        assertEquals(0, lineOf(productA)?.unitsSold)
    }

    @Test
    fun testASalePublishedTwiceInARowIsCountedOnce() {
        val sale = sale(2, productA)

        publish(sale)
        publish(sale)

        assertEquals(2, lineOf(productA)?.unitsSold)
        assertEquals(1, orders())
    }

    @Test
    fun testARecordWrittenUnderAnEarlierClaimIsLeftOut() {
        claim(1)
        publish(sale(2, productA), epoch = 1)
        claim(2)

        publish(sale(3, productA), epoch = 1)

        assertEquals(2, lineOf(productA)?.unitsSold)
    }

    @Test
    fun testAnEventThatChangesNoSalesOnlyMovesThePositionOn() {
        publish(sale(2, productA))
        publish(CheckoutPaid(CheckoutId.random(), ReservationId.random()))

        assertEquals(1, orders())
        assertEquals("1", report()[ReportKeys.positionOf(0)]?.let { String(it) })
    }

    @Test
    fun testAClaimMarkerAndAFencedRecordMoveThePositionOnToo() {
        claim(2)
        publish(sale(3, productA), epoch = 1)

        assertNull(orders())
        assertEquals("1", report()[ReportKeys.positionOf(0)]?.let { String(it) })
    }

    private companion object {
        const val SALES = "sales"
        const val REPORT = "report"
    }
}
