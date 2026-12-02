package io.dfox.commerce.service.sales.order

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.domain.payments.published.RefundRejected
import io.dfox.commerce.domain.payments.published.RefundSucceeded
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.order.OrderNotFound
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.domain.sales.order.OrderVersionConflict
import io.dfox.commerce.domain.sales.order.ReturnExceedsPurchase
import io.dfox.commerce.domain.sales.order.ReturnRequestReused
import io.dfox.commerce.domain.sales.order.ReturnStatus
import io.dfox.commerce.domain.sales.order.UnexpectedReturnStatus
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.sales.order.ReturnServiceError.OrderRefused
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid
import kotlin.time.Instant

/**
 * Sales' part in a return, one step at a time. The other contexts' parts, and the events that
 * carry a return between them, are tested together on the real repositories in commerce-kafka, as ReturnChoreographyTest.
 */
class ReturnServiceTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val lamp = ProductId.random()
    private val orderRepository = mockk<OrderRepository>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val service = ReturnService(orderRepository, serviceLog) { at }

    // An order for 3 lamps at $10.00, with no returns
    private val placed = Order.applyPlaced(
        Order.place(
            OrderId.random(),
            cartId = CartId.random(),
            lines = listOf(
                OrderLine(
                    productId = lamp,
                    sku = sku("LAMP"),
                    translations = ProductTranslations.default("Lamp", "A lamp").unwrap(),
                    quantity = 3,
                    unitPrice = Money.usd(1000).unwrap(),
                    photo = null
                )
            ),
            captureId = "capture-1",
            placedAt = at
        )
    )
    private val requestId = Uuid.random()
    private val returnId = placed.returnIdFor(requestId)

    // Every event the order repository saved, in order
    private val saves = mutableListOf<OrderEvent>()

    init {
        coEvery { orderRepository.findById(placed.id) } returns placed
        coEvery { orderRepository.save(capture(saves)) } returns Ok(Unit)
    }

    /** [order] with a return of [quantity] lamps started by [requestId] */
    private fun withReturn(order: Order = placed, quantity: Int = 1): Order =
        order.applyEvent(order.startReturn(returnId, mapOf(lamp to quantity), at).unwrap())

    /** The order with its return of 1 lamp restocked */
    private fun restocked(): Order {
        val started = withReturn()
        return started.applyEvent(started.recordRestocked(returnId, at).unwrap())
    }

    @Test
    fun `starting a return only records it on the order`() = runBlocking {
        val order = service.startReturn(placed.id, requestId, mapOf(lamp to 2)).unwrap()

        assertEquals(ReturnStatus.Started, order.returns.single().status)
        assertEquals(listOf<OrderEvent>(placed.startReturn(returnId, mapOf(lamp to 2), at).unwrap()), saves)
    }

    @Test
    fun `the order refuses more than can come back`() = runBlocking {
        coEvery { orderRepository.findById(placed.id) } returns withReturn(quantity = 2)

        val error = OrderRefused(ReturnExceedsPurchase(lamp, returnable = 1, requested = 2))
        assertEquals(error, service.startReturn(placed.id, Uuid.random(), mapOf(lamp to 2)).getError())
        coVerifyCalled { serviceLog.recordError(error) }
        coVerifyCalled(times = 0) { orderRepository.save(any()) }
    }

    @Test
    fun `a request sent again returns the order without starting a second return`() = runBlocking {
        val started = withReturn()
        coEvery { orderRepository.findById(placed.id) } returns started

        assertEquals(started, service.startReturn(placed.id, requestId, mapOf(lamp to 1)).unwrap())
        coVerifyCalled(times = 0) { orderRepository.save(any()) }
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun `two copies of a request sent at once both return the order with one return`() = runBlocking {
        // The twin saves the return just before this request does, so this one's save conflicts
        val started = withReturn()
        coEvery { orderRepository.findById(placed.id) } returnsMany listOf(placed, started)
        coEvery { orderRepository.save(placed.startReturn(returnId, mapOf(lamp to 1), at).unwrap()) } returns
            Err(OrderVersionConflict(placed.id, currentVersion = 1, sequenceNumber = 1))

        assertEquals(started, service.startReturn(placed.id, requestId, mapOf(lamp to 1)).unwrap())
        coVerifyCalled(times = 0) { serviceLog.recordError(any()) }
    }

    @Test
    fun `a request sent again with other items is refused`() = runBlocking {
        coEvery { orderRepository.findById(placed.id) } returns withReturn()

        assertEquals(
            OrderRefused(ReturnRequestReused(returnId)),
            service.startReturn(placed.id, requestId, mapOf(lamp to 2)).getError()
        )
        coVerifyCalled(times = 0) { orderRepository.save(any()) }
    }

    @Test
    fun `an unknown order is reported`() = runBlocking {
        val orderId = OrderId.random()
        coEvery { orderRepository.findById(orderId) } returns null

        val error = OrderRefused(OrderNotFound(orderId))
        assertEquals(error, service.startReturn(orderId, Uuid.random(), mapOf(lamp to 1)).getError())
        coVerifyCalled { serviceLog.recordError(error) }
    }

    @Test
    fun `stock restocked for a started return records it`() = runBlocking {
        val started = withReturn()
        coEvery { orderRepository.findByReturn(returnId) } returns started

        service.handle(StockRestocked(RestockId(returnId.value))).unwrap()

        assertEquals(listOf<OrderEvent>(started.recordRestocked(returnId, at).unwrap()), saves)
    }

    @Test
    fun `a refund for a restocked return records it`() = runBlocking {
        val restocked = restocked()
        coEvery { orderRepository.findByReturn(returnId) } returns restocked

        service.handle(RefundSucceeded(returnId.toString(), "re_1", Money.usd(1000).unwrap())).unwrap()

        assertEquals(listOf<OrderEvent>(restocked.recordRefunded(returnId, "re_1", at).unwrap()), saves)
    }

    @Test
    fun `a rejected refund ends the return for a person to sort out`() = runBlocking {
        val restocked = restocked()
        coEvery { orderRepository.findByReturn(returnId) } returns restocked

        service.handle(RefundRejected(returnId.toString())).unwrap()

        assertEquals(listOf<OrderEvent>(restocked.recordRefundFailed(returnId, at).unwrap()), saves)
    }

    @Test
    fun `an event for a step the return hasn't reached is refused so it's tried again rather than dropped`() = runBlocking {
        coEvery { orderRepository.findByReturn(returnId) } returns withReturn()

        val early = RefundSucceeded(returnId.toString(), "re_1", Money.usd(1000).unwrap())

        assertEquals(Err(OrderRefused(UnexpectedReturnStatus(returnId, ReturnStatus.Started))), service.handle(early))
        coVerifyCalled(times = 0) { orderRepository.save(any()) }
    }

    @Test
    fun `an event for a step the return has moved past was handled before so it's left alone`() = runBlocking {
        coEvery { orderRepository.findByReturn(returnId) } returns restocked()

        service.handle(StockRestocked(RestockId(returnId.value))).unwrap()

        coVerifyCalled(times = 0) { orderRepository.save(any()) }
    }

    @Test
    fun `a restock that isn't a returns is left alone`() = runBlocking {
        val restockId = RestockId.random()
        coEvery { orderRepository.findByReturn(ReturnId(restockId.value)) } returns null

        service.handle(StockRestocked(restockId)).unwrap()

        coVerifyCalled(times = 0) { orderRepository.save(any()) }
    }

    @Test
    fun `a refund whose reference isn't a return is left alone`() = runBlocking {
        service.handle(RefundRejected("not-a-return")).unwrap()

        coVerifyCalled(times = 0) { orderRepository.findByReturn(any()) }
    }

    @Test
    fun `a step that meets a version conflict is an error so the event is handled again`() = runBlocking {
        val started = withReturn()
        coEvery { orderRepository.findByReturn(returnId) } returns started
        val conflict = OrderVersionConflict(placed.id, currentVersion = 2, sequenceNumber = 2)
        coEvery { orderRepository.save(started.recordRestocked(returnId, at).unwrap()) } returns Err(conflict)

        assertEquals(OrderRefused(conflict), service.handle(StockRestocked(RestockId(returnId.value))).getError())
        coVerifyCalled { serviceLog.recordError(OrderRefused(conflict)) }
    }
}
