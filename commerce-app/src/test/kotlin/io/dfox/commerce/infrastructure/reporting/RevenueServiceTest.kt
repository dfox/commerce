package io.dfox.commerce.infrastructure.reporting

import io.dfox.commerce.domain.sales.order.ReturnId
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.order.OrderId
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.order.OrderPlaced
import io.dfox.commerce.domain.sales.order.OrderRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import io.dfox.commerce.infrastructure.sales.order.InMemoryOrderRepository

class RevenueServiceTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val repository = InMemoryOrderRepository()

    private fun placed(quantity: Int, price: Long): OrderPlaced =
        Order.place(
            id = OrderId.random(),
            cartId = CartId.random(),
            lines = listOf(
                OrderLine(
                    productId = ProductId.random(),
                    sku = sku("SKU"),
                    translations = ProductTranslations.default("Lamp", "A description").unwrap(),
                    quantity,
                    unitPrice = Money.usd(price).unwrap()
                )
            ),
            captureId = "cap_test",
            placedAt = at
        )

    private suspend fun RevenueService.awaitTotal(minorUnits: Long) {
        val _ = withTimeout(10.seconds) { total.first { it == Money.usd(minorUnits).unwrap() } }
    }

    @Test
    fun testStartsAtZeroWithNoOrders() = runBlocking {
        val revenue = RevenueService(repository)

        val job = revenue.launchIn(this)
        revenue.awaitTotal(0)
        job.cancel()
    }

    @Test
    fun testHasNoTotalUntilTheRepositoryHasBeenRead() = runBlocking {
        val revenue = RevenueService(repository)

        assertEquals(null, withTimeoutOrNull(100) { revenue.total.first() })
    }

    @Test
    fun testStartsFromTheOrdersInTheRepository() = runBlocking {
        repository.save(placed(2, 1000)).unwrap()
        repository.save(placed(1, 500)).unwrap()
        val revenue = RevenueService(repository)

        val job = revenue.launchIn(this)
        revenue.awaitTotal(2500)
        job.cancel()
    }

    @Test
    fun testAddsEachOrderAsItIsPlaced() = runBlocking {
        val revenue = RevenueService(repository)
        val job = revenue.launchIn(this)
        revenue.awaitTotal(0)

        repository.save(placed(1, 1000)).unwrap()
        revenue.awaitTotal(1000)
        repository.save(placed(1, 250)).unwrap()
        revenue.awaitTotal(1250)

        job.cancel()
    }

    @Test
    fun testCountsAnOrderInBothTheRepositoryAndTheReplayedEventsOnce() = runBlocking {
        repository.save(placed(2, 1000)).unwrap()
        val revenue = RevenueService(repository)

        val job = revenue.launchIn(this)
        revenue.awaitTotal(2000)
        repository.save(placed(1, 1)).unwrap()
        revenue.awaitTotal(2001)
        job.cancel()
    }

    @Test
    fun testDoesNotMissAnOrderPlacedDuringTheRead() = runBlocking {
        val racing = object : OrderRepository by repository {
            override suspend fun findAll(): List<Order> {
                val orders = repository.findAll()
                repository.save(placed(1, 700)).unwrap()
                return orders
            }
        }
        repository.save(placed(1, 300)).unwrap()
        val revenue = RevenueService(racing)

        val job = revenue.launchIn(this)
        revenue.awaitTotal(1000)
        job.cancel()
    }

    @Test
    fun testCollectorsGetTheCurrentTotalAndThenEachNewOne() = runBlocking {
        val revenue = RevenueService(repository)
        val job = revenue.launchIn(this)
        revenue.awaitTotal(0)
        repository.save(placed(1, 100)).unwrap()
        revenue.awaitTotal(100)

        val received = async { revenue.total.take(2).toList() }
        yield()
        repository.save(placed(1, 50)).unwrap()

        assertEquals(listOf(Money.usd(100).unwrap(), Money.usd(150).unwrap()), withTimeout(10.seconds) { received.await() })
        job.cancel()
    }

    /** The events that refund [quantity] of the order's only line, at $10.00 each */
    private fun refundOf(order: OrderPlaced, quantity: Int): List<OrderEvent> {
        val returnId = ReturnId.random()
        val placed = Order.applyPlaced(order)
        val started = placed.startReturn(returnId, mapOf(order.lines[0].productId to quantity), at).unwrap()
        val restocked = placed.applyEvent(started).recordRestocked(returnId, at).unwrap()
        val refunded = placed.applyEvent(started).applyEvent(restocked).recordRefunded(returnId, "re_1", at).unwrap()
        return listOf(started, restocked, refunded)
    }

    @Test
    fun testTakesOffEachRefundAsItIsMade() = runBlocking {
        val order = placed(2, 1000)
        repository.save(order).unwrap()
        val revenue = RevenueService(repository)
        val job = revenue.launchIn(this)
        revenue.awaitTotal(2000)

        refundOf(order, 1).forEach { repository.save(it).unwrap() }
        revenue.awaitTotal(1000)
        job.cancel()
    }

    @Test
    fun testStartsFromWhatOrdersTookLessWhatWasRefunded() = runBlocking {
        val order = placed(2, 1000)
        repository.save(order).unwrap()
        refundOf(order, 1).forEach { repository.save(it).unwrap() }
        val revenue = RevenueService(repository)

        val job = revenue.launchIn(this)
        revenue.awaitTotal(1000)
        job.cancel()
    }
}
