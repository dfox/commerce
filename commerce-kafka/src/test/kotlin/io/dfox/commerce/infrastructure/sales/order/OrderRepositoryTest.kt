package io.dfox.commerce.infrastructure.sales.order

import io.dfox.commerce.infrastructure.messaging.kafka.sales.order.StreamsOrderRepository
import io.dfox.commerce.infrastructure.messaging.kafka.TestLogs
import kotlin.test.AfterTest
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.sales.cart.CartId
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.*
import io.dfox.commerce.domain.sales.order.*
import io.dfox.commerce.domain.catalog.published.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events

class OrderRepositoryTest {

    private val logs = TestLogs()
    private val aggregates = logs.aggregates()

    @AfterTest
    fun closeLogs() = logs.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val orders = logs.log(TopicSpecs.orders)
    private val repository = StreamsOrderRepository(aggregates)

    private fun placed(id: OrderId = OrderId.random(), placedAt: Instant = at) =
        Order.place(
            id,
            cartId = CartId.random(),
            lines = listOf(
                OrderLine(
                    productId = ProductId.random(),
                    sku = sku("SKU"),
                    translations = ProductTranslations.default("Lamp", "A description").unwrap(),
                    quantity = 2,
                    unitPrice = Money.usd(1000).unwrap(),
                    photo = null
                )
            ),
            captureId = "cap_test",
            placedAt
        )

    @Test
    fun `find by ID returns null for unknown order`() = runBlocking {
        assertNull(repository.findById(OrderId.random()))
    }

    @Test
    fun `finds what was saved`() = runBlocking {
        val event = placed()

        repository.save(event).unwrap()

        assertEquals(Order.applyPlaced(event), repository.findById(event.orderId))
    }

    @Test
    fun `pages are newest first`() = runBlocking {
        val oldest = placed(placedAt = at)
        val newest = placed(placedAt = at + 2.minutes)
        val middle = placed(placedAt = at + 1.minutes)
        listOf(oldest, newest, middle).forEach { repository.save(it).unwrap() }

        val first = repository.findPage(after = null, size = 2)
        val last = repository.findPage(first.next, size = 2)

        assertEquals(listOf(newest.orderId, middle.orderId), first.items.map { it.id })
        assertEquals(OrderCursor(middle.createdAt, middle.orderId), first.next)
        assertEquals(listOf(oldest.orderId), last.items.map { it.id })
        assertNull(last.next)
    }

    @Test
    fun `orders placed at the same moment are each on exactly one page`() = runBlocking {
        val orders = List(5) { placed(placedAt = at) }
        orders.forEach { repository.save(it).unwrap() }

        val first = repository.findPage(after = null, size = 2)
        val second = repository.findPage(first.next, size = 2)
        val last = repository.findPage(second.next, size = 2)

        val read = (first.items + second.items + last.items).map { it.id }
        assertEquals(orders.map { it.orderId }.toSet(), read.toSet())
        assertEquals(5, read.size)
    }

    @Test
    fun `an order placed after the first page isn't on the next`() = runBlocking {
        listOf(at, at + 1.minutes).forEach { repository.save(placed(placedAt = it)).unwrap() }
        val first = repository.findPage(after = null, size = 1)

        repository.save(placed(placedAt = at + 2.minutes)).unwrap()

        assertEquals(1, repository.findPage(first.next, size = 10).items.size)
    }

    @Test
    fun `saving an order twice fails and keeps the first`() = runBlocking {
        val id = OrderId.random()
        val first = placed(id)
        repository.save(first).unwrap()

        assertEquals(OrderAlreadyExists(id), repository.save(placed(id, at + 1.minutes)).getError())
        assertEquals(Order.applyPlaced(first), repository.findById(id))
    }

    @Test
    fun `only one of many concurrent saves wins`() = runBlocking {
        val id = OrderId.random()

        val results = (1..50).map {
            async(Dispatchers.Default) { repository.save(placed(id)) }
        }.awaitAll()

        assertEquals(1, results.count { it.isOk })
        assertEquals(1, orders.events().size)
    }

    @Test
    fun `records only saved events in its topic`() = runBlocking {
        val id = OrderId.random()
        val first = placed(id)
        repository.save(first).unwrap()
        val _ = repository.save(placed(id)).getError()

        assertEquals(listOf<OrderEvent>(first), orders.events())
    }

    @Test
    fun `saves a change only at the next version`() = runBlocking {
        val order = placed()
        repository.save(order).unwrap()
        val returnId = ReturnId.random()
        val started = assertNotNull(repository.findById(order.orderId))
            .startReturn(returnId, mapOf(order.lines[0].productId to 1), at)
            .unwrap()

        repository.save(started).unwrap()

        assertEquals(1, repository.findById(order.orderId)?.version)
        assertEquals(
            OrderVersionConflict(order.orderId, currentVersion = 1, sequenceNumber = 1),
            repository.save(started).getError()
        )
        assertEquals(listOf(OrderPlaced::class, ReturnStarted::class), orders.events().map { it::class })
        assertEquals(order.orderId, repository.findByReturn(returnId)?.id)
        assertNull(repository.findByReturn(ReturnId.random()))
    }

    @Test
    fun `a change to an unknown order is refused`() = runBlocking {
        val orderId = OrderId.random()

        assertEquals(
            OrderNotFound(orderId),
            repository.save(ReturnRefundFailed(orderId, sequenceNumber = 1, createdAt = at, ReturnId.random())).getError()
        )
    }
}
