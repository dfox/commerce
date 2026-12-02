package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutRepositoryError
import io.dfox.commerce.domain.sales.checkout.CheckoutStarted
import io.dfox.commerce.domain.sales.checkout.CheckoutVersionConflict
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.order.OrderPlaced
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.sales.checkout.StreamsCheckoutRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.order.StreamsOrderRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Checkouts and orders saved as commands through Kafka Streams, on a real broker, with what sales tells the other contexts */
class StreamsCheckoutAndOrderRepositoryTest {

    private val logs = TestLogs()
    // The topics their events and what sales publishes go to, made first, as KafkaTopics makes them
    private val salesLog = logs.log(TopicSpecs.sales)
    private val checkoutsLog = logs.log(TopicSpecs.checkouts)
    private val ordersLog = logs.log(TopicSpecs.orders)
    private val nodes = mutableListOf<StreamsAggregates>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val productId = ProductId.random()
    private val ten = Money.usd(1000).unwrap()

    @AfterTest
    fun close() {
        scope.cancel()
        nodes.forEach { it.close() }
        logs.close()
    }

    private suspend fun node(): StreamsAggregates =
        StreamsAggregates(logs.config, createTempDirectory("aggregates-test"), waitLimit = 1.minutes)
            .also { aggregates ->
                nodes.add(aggregates)
                aggregates.start(scope)
            }

    private fun started(aggregates: StreamsAggregates, cartId: CartId = CartId.random(), expiresAt: Instant = at + 10.minutes): CheckoutStarted =
        Checkout.create(
            StreamsCheckoutRepository(aggregates).newId(cartId),
            cartId,
            cartVersion = 1,
            reservationId = ReservationId.random(),
            lines = listOf(CheckoutLine(productId, quantity = 1, unitPrice = ten)),
            expiresAt = expiresAt,
            at = at
        )

    private fun placed(placedAt: Instant = at): OrderPlaced =
        Order.place(
            OrderId.random(),
            cartId = CartId.random(),
            lines = listOf(OrderLine(productId, sku("KIT-1"), ProductTranslations.default("Lamp", "A lamp").unwrap(), quantity = 2, unitPrice = ten, photo = null)),
            captureId = "cap_1",
            placedAt = placedAt
        )

    @Test
    fun `a paid checkout is no longer its cart's open one and sales told of it once`() = runBlocking {
        val node = node()
        val checkouts = StreamsCheckoutRepository(node)
        val started = started(node)
        checkouts.save(started).unwrap()
        assertEquals(started.checkoutId, checkouts.findOpen(started.cartId)?.id)

        val begin = Checkout.applyStarted(started).beginCompletion(at).unwrap()
        checkouts.save(begin).unwrap()
        val paying = Checkout.applyStarted(started).applyEvent(begin)
        assertEquals(listOf(started.checkoutId), checkouts.findCompleting(since = at + 1.seconds).map { it.id })

        checkouts.save(checkNotNull(paying.completing).complete(at)).unwrap()

        assertNull(checkouts.findOpen(started.cartId))
        assertEquals(emptyList(), checkouts.findCompleting(since = at + 1.seconds))
        assertEquals(listOf(CheckoutPaid(started.checkoutId, started.reservationId)), salesLog.readAll().toList().map { it.event.unwrap() })
        assertEquals(3, checkoutsLog.readAll().toList().size)
    }

    @Test
    fun `only one of two requests can begin paying for a checkout`() = runBlocking {
        val firstNode = node()
        val first = StreamsCheckoutRepository(firstNode)
        val second = StreamsCheckoutRepository(node())
        val started = started(firstNode)
        first.save(started).unwrap()
        val begin = Checkout.applyStarted(started).beginCompletion(at).unwrap()

        val saves: List<Result<Unit, CheckoutRepositoryError>> = listOf(first, second)
            .map { checkouts -> async(Dispatchers.Default) { checkouts.save(begin) } }
            .map { it.await() }

        assertEquals(1, saves.count { it.isOk })
        assertEquals(listOf(CheckoutVersionConflict(started.checkoutId, 1, 1)), saves.mapNotNull { it.getError() })
        // The node that lost reads what beat it, as the service does to see that it's done
        assertEquals(listOf(1, 1), listOf(first, second).map { it.findById(started.checkoutId)?.version })
    }

    @Test
    fun `active checkouts come due soonest first`() = runBlocking {
        val node = node()
        val checkouts = StreamsCheckoutRepository(node)
        val later = started(node, expiresAt = at + 20.minutes)
        val sooner = started(node, expiresAt = at + 10.minutes)
        checkouts.save(later).unwrap()
        checkouts.save(sooner).unwrap()

        assertEquals(listOf(sooner.checkoutId), checkouts.findDue(at + 15.minutes, after = null, size = 10).items.map { it.id })
        assertEquals(listOf(sooner.checkoutId, later.checkoutId), checkouts.findDue(at + 30.minutes, after = null, size = 10).items.map { it.id })
    }

    @Test
    fun `orders come newest first and a return finds its order and sales told of each`() = runBlocking {
        val orders = StreamsOrderRepository(node())
        val older = placed(placedAt = at)
        val newer = placed(placedAt = at + 1.minutes)
        orders.save(older).unwrap()
        orders.save(newer).unwrap()
        val returnId = ReturnId.random()
        orders.save(Order.applyPlaced(older).startReturn(returnId, mapOf(productId to 1), at).unwrap()).unwrap()

        val first = orders.findPage(after = null, size = 1)
        val rest = orders.findPage(first.next, size = 1)

        assertEquals(listOf(newer.orderId), first.items.map { it.id })
        assertEquals(listOf(older.orderId), rest.items.map { it.id })
        assertEquals(older.orderId, orders.findByReturn(returnId)?.id)
        // Each once, though not in one order, since the orders' keys can be in different partitions
        val told = salesLog.readAll().toList().map { it.event.unwrap() }
        assertEquals(setOf(older.orderId, newer.orderId), told.filterIsInstance<SaleRecorded>().map { it.orderId }.toSet())
        assertEquals(2, told.count { it is SaleRecorded })
        assertEquals(listOf(returnId), told.filterIsInstance<ReturnAccepted>().map { it.returnId })
    }
}
