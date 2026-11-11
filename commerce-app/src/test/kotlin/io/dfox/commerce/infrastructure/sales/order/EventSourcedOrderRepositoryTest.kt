package io.dfox.commerce.infrastructure.sales.order


import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.sales.cart.CartId
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.*
import io.dfox.commerce.domain.sales.order.*
import io.dfox.commerce.domain.catalog.product.*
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
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.messaging.storeIn

class EventSourcedOrderRepositoryTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val sales = InMemoryEventLog(TopicSpecs.sales)
    private val orders = InMemoryEventLog(TopicSpecs.orders)
    private val repository = EventSourcedOrderRepository(storeIn(orders), sales)

    private suspend fun published() = sales.events()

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
                    unitPrice = Money.usd(1000).unwrap()
                )
            ),
            captureId = "cap_test",
            placedAt
        )

    @Test
    fun testFindByIdReturnsNullForUnknownOrder() = runBlocking {
        assertNull(repository.findById(OrderId.random()))
    }

    @Test
    fun testFindsWhatWasSaved() = runBlocking {
        val event = placed()

        repository.save(event).unwrap()

        assertEquals(Order.applyPlaced(event), repository.findById(event.orderId))
    }

    @Test
    fun testPagesAreNewestFirst() = runBlocking {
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
    fun testOrdersPlacedAtTheSameMomentAreEachOnExactlyOnePage() = runBlocking {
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
    fun testAnOrderPlacedAfterTheFirstPageIsntOnTheNext() = runBlocking {
        listOf(at, at + 1.minutes).forEach { repository.save(placed(placedAt = it)).unwrap() }
        val first = repository.findPage(after = null, size = 1)

        repository.save(placed(placedAt = at + 2.minutes)).unwrap()

        assertEquals(1, repository.findPage(first.next, size = 10).items.size)
    }

    @Test
    fun testSavingAnOrderTwiceFailsAndKeepsTheFirst() = runBlocking {
        val id = OrderId.random()
        val first = placed(id)
        repository.save(first).unwrap()

        assertEquals(OrderAlreadyExists(id), repository.save(placed(id, at + 1.minutes)).getError())
        assertEquals(Order.applyPlaced(first), repository.findById(id))
    }

    @Test
    fun testOnlyOneOfManyConcurrentSavesWins() = runBlocking {
        val id = OrderId.random()

        val results = (1..50).map {
            async(Dispatchers.Default) { repository.save(placed(id)) }
        }.awaitAll()

        assertEquals(1, results.count { it.isOk })
        assertEquals(1, orders.events().size)
    }

    @Test
    fun testRecordsOnlySavedEventsInItsTopic() = runBlocking {
        val id = OrderId.random()
        val first = placed(id)
        repository.save(first).unwrap()
        val _ = repository.save(placed(id)).getError()

        assertEquals(listOf<OrderEvent>(first), orders.events())
    }

    @Test
    fun testPublishesEachSavedSaleToSalesButNotARefusedOne() = runBlocking {
        val first = placed()
        val second = placed()
        repository.save(first).unwrap()
        repository.save(second).unwrap()
        val _ = repository.save(first).getError()

        // Each order is its own key, so the log keeps no order between them
        val sold = published().map { (it as SaleRecorded).orderId }
        assertEquals(2, sold.size)
        assertEquals(setOf(first.orderId, second.orderId), sold.toSet())
    }

    @Test
    fun testSavesAChangeOnlyAtTheNextVersion() = runBlocking {
        val order = placed()
        repository.save(order).unwrap()
        val returnId = ReturnId.random()
        val started = assertNotNull(repository.findById(order.orderId))
            .startReturn(returnId, mapOf(order.lines[0].productId to 1), at)
            .unwrap()

        repository.save(started).unwrap()

        assertEquals(1, repository.findById(order.orderId)?.version)
        assertEquals(
            OrderVersionConflict(order.orderId, expected = 0, actual = 1),
            repository.save(started).getError()
        )
        assertEquals(
            listOf(SaleRecorded::class, ReturnAccepted::class),
            published().map { it::class }
        )
        assertEquals(order.orderId, repository.findByReturn(returnId)?.id)
        assertNull(repository.findByReturn(ReturnId.random()))
    }

    @Test
    fun testAChangeToAnUnknownOrderIsRefused() = runBlocking {
        val orderId = OrderId.random()

        assertEquals(
            OrderNotFound(orderId),
            repository.save(ReturnRestocked(orderId, sequenceNumber = 1, createdAt = at, ReturnId.random())).getError()
        )
    }

    @Test
    fun testAnotherCopyOfTheRepositoryRebuildsOrdersAndTheirPlacesFromTheTopic() = runBlocking {
        val older = placed(placedAt = at)
        val newer = placed(placedAt = at + 1.minutes)
        listOf(older, newer).forEach { repository.save(it).unwrap() }

        val rebuilt = EventSourcedOrderRepository(storeIn(orders), sales)

        assertEquals(listOf(newer.orderId, older.orderId), rebuilt.findPage(after = null, size = 10).items.map { it.id })
        assertEquals(repository.findById(older.orderId), rebuilt.findById(older.orderId))
    }
}
