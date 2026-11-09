package io.dfox.commerce.service.sales.order

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.order.OrderId
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.order.OrderNotFound
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.domain.sales.order.OrderRepositoryError
import io.dfox.commerce.domain.sales.order.OrderVersionConflict
import io.dfox.commerce.domain.sales.order.ReturnExceedsPurchase
import io.dfox.commerce.domain.sales.order.ReturnRestocked
import io.dfox.commerce.domain.sales.order.ReturnStatus
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.payments.PaymentRefunded
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.Refund
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.infrastructure.inventory.InMemoryInventoryRepository
import io.dfox.commerce.infrastructure.sales.order.InMemoryOrderRepository
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.infrastructure.payments.paid
import io.dfox.commerce.infrastructure.payments.refundFailingCard
import io.dfox.commerce.infrastructure.payments.succeedingCard
import io.dfox.commerce.service.sales.order.ReturnServiceError.OrderRefused
import io.dfox.commerce.service.sales.order.ReturnServiceError.PaymentRefused
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Instant

class ReturnServiceTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val lamp = ProductId.random()
    private val orderRepository = InMemoryOrderRepository()
    private val inventoryRepository = InMemoryInventoryRepository()
    private val processor = FakePaymentProcessor { at }

    /** Can't be reached while [down], as if the processor were having an outage */
    private class UnreachablePaymentProcessor(
        private val delegate: PaymentProcessor,
        var down: Boolean = true
    ) : PaymentProcessor by delegate {

        override suspend fun refund(
            captureId: String,
            amount: Money,
            reference: String,
            idempotencyKey: String
        ): Result<Refund, PaymentError> =
            if (down) Err(PaymentUnavailable) else delegate.refund(captureId, amount, reference, idempotencyKey)
    }

    /** Fails to record the first restock, as if the server stopped just after the stock came back */
    private class StoppingOrderRepository(
        private val delegate: OrderRepository
    ) : OrderRepository by delegate {
        private var stopped = false

        override suspend fun save(event: OrderEvent): Result<Unit, OrderRepositoryError> =
            if (event is ReturnRestocked && !stopped) {
                stopped = true
                Err(OrderVersionConflict(event.orderId, expected = event.sequenceNumber - 1, actual = -1))
            }
            else {
                delegate.save(event)
            }
    }

    private fun service(
        orders: OrderRepository = orderRepository,
        payments: PaymentProcessor = processor
    ) = ReturnService(orders, inventoryRepository, payments) { at }

    // An order for 3 lamps at $10.00, paid with [method]
    private suspend fun placeOrder(method: PaymentMethod = succeedingCard): OrderId {
        val capture: Capture = processor.paid(Money.usd(3000).unwrap(), method)
        val id = OrderId.random()
        orderRepository.save(
            Order.place(
                id,
                cartId = CartId.random(),
                lines = listOf(
                    OrderLine(
                        productId = lamp,
                        sku = sku("LAMP"),
                        translations = ProductTranslations.default("Lamp", "A lamp").unwrap(),
                        quantity = 3,
                        unitPrice = Money.usd(1000).unwrap()
                    )
                ),
                captureId = capture.id,
                placedAt = at
            )
        ).unwrap()
        return id
    }

    private suspend fun statusOf(orderId: OrderId): ReturnStatus? =
        orderRepository.findById(orderId)?.returns?.single()?.status

    private fun refunds() = processor.events.replayCache.filterIsInstance<PaymentRefunded>()

    @Test
    fun testAReturnRestocksAndRefundsStraightAway() = runBlocking {
        val orderId = placeOrder()

        val order = service().startReturn(orderId, mapOf(lamp to 2)).unwrap()

        val orderReturn = order.returns.single()
        assertEquals(ReturnStatus.Refunded(refunds().single().refundId), orderReturn.status)
        assertEquals(Money.usd(2000).unwrap(), refunds().single().amount)
        assertEquals(2, inventoryRepository.findItem(lamp)?.onHand)
        assertEquals(Money.usd(2000).unwrap(), order.refunded)
    }

    @Test
    fun testAReturnWaitsForAnUnavailableProcessorAndFinishesWhenResumed() = runBlocking {
        val orderId = placeOrder()
        val unreachable = UnreachablePaymentProcessor(processor)
        val service = service(payments = unreachable)

        val order = service.startReturn(orderId, mapOf(lamp to 1)).unwrap()

        assertEquals(ReturnStatus.Restocked, order.returns.single().status)
        assertEquals(PaymentRefused(PaymentUnavailable), service.errors.replayCache.last())
        assertEquals(emptyList(), refunds())

        unreachable.down = false
        val resumed = service.resumeReturns()

        assertEquals(listOf(ReturnsResumed(at, resumed = 1, finished = 1)), resumed)
        assertEquals(ReturnStatus.Refunded(refunds().single().refundId), statusOf(orderId))
        assertEquals(1, inventoryRepository.findItem(lamp)?.onHand)
    }

    @Test
    fun testAStepRepeatedAfterAStopDoesNotRestockTwice() = runBlocking {
        val orderId = placeOrder()
        val stopping = service(orders = StoppingOrderRepository(orderRepository))

        val _ = stopping.startReturn(orderId, mapOf(lamp to 2)).unwrap()

        // The stock came back, but the order didn't hear of it
        assertEquals(ReturnStatus.Started, statusOf(orderId))
        assertEquals(2, inventoryRepository.findItem(lamp)?.onHand)

        val _ = stopping.resumeReturns()

        assertEquals(ReturnStatus.Refunded(refunds().single().refundId), statusOf(orderId))
        assertEquals(2, inventoryRepository.findItem(lamp)?.onHand)
    }

    @Test
    fun testResumingAgainRefundsNothingMore() = runBlocking {
        val orderId = placeOrder()
        val service = service()
        val _ = service.startReturn(orderId, mapOf(lamp to 1)).unwrap()

        assertEquals(emptyList(), service.resumeReturns())
        assertEquals(1, refunds().size)
        assertEquals(1, inventoryRepository.findItem(lamp)?.onHand)
    }

    @Test
    fun testARefusedRefundEndsTheReturnForAPersonToSortOut() = runBlocking {
        val orderId = placeOrder(refundFailingCard)

        val order = service().startReturn(orderId, mapOf(lamp to 1)).unwrap()

        assertEquals(ReturnStatus.RefundFailed, order.returns.single().status)
        assertEquals(1, inventoryRepository.findItem(lamp)?.onHand)
        assertEquals(emptyList(), order.unfinishedReturns)
    }

    @Test
    fun testTheOrderRefusesMoreThanCanComeBack() = runBlocking {
        val orderId = placeOrder()
        val service = service()
        val _ = service.startReturn(orderId, mapOf(lamp to 2)).unwrap()

        val error = OrderRefused(ReturnExceedsPurchase(lamp, returnable = 1, requested = 2))
        assertEquals(error, service.startReturn(orderId, mapOf(lamp to 2)).getError())
        assertEquals(error, service.errors.replayCache.last())
        assertEquals(1, assertNotNull(orderRepository.findById(orderId)).returns.size)
    }

    @Test
    fun testAnUnknownOrderIsReported() = runBlocking {
        val orderId = OrderId.random()

        assertEquals(OrderRefused(OrderNotFound(orderId)), service().startReturn(orderId, mapOf(lamp to 1)).getError())
    }
}
