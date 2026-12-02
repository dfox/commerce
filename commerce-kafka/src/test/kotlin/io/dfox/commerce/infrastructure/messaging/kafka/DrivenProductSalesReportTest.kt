package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.service.reporting.SalesSummary
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The sales report run in-process, as other modules' tests read it, over a test's own sales log */
class DrivenProductSalesReportTest {

    private val logs = TestLogs()
    private val sales = logs.log(TopicSpecs.sales)
    private val report = logs.salesReport()
    private val productId = ProductId.random()

    @AfterTest
    fun close() = logs.close()

    private fun sale(quantity: Int): SaleRecorded {
        val total = Money.usd(1000L * quantity).unwrap()
        return SaleRecorded(OrderId.random(), lines = listOf(SalesLine(productId, quantity, total)), total)
    }

    @Test
    fun `a read counts every sale published before it and a rebuild counts them again`() = runBlocking {
        sales.publish(sale(2))
        assertEquals(SalesSummary(orders = 1, revenue = Money.usd(2000).unwrap()), report.findSummary())

        sales.publish(sale(1))

        assertEquals(listOf(3), report.findPage(after = null, size = 10).items.map { it.unitsSold })
        assertEquals(SalesSummary(orders = 2, revenue = Money.usd(3000).unwrap()), report.rebuild())
        assertEquals(listOf(3), report.findPage(after = null, size = 10).items.map { it.unitsSold })
    }
}
