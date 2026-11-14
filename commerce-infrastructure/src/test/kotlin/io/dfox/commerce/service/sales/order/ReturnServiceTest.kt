package io.dfox.commerce.service.sales.order

import io.dfox.commerce.infrastructure.deadLetterRepository
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.domain.payments.published.RefundSucceeded
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.payments.PaymentRefunded
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.Refund
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.order.OrderNotFound
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.domain.sales.order.OrderRepositoryError
import io.dfox.commerce.domain.sales.order.ReturnExceedsPurchase
import io.dfox.commerce.domain.sales.order.ReturnRequestReused
import io.dfox.commerce.domain.sales.order.ReturnStatus
import io.dfox.commerce.domain.sales.order.UnexpectedReturnStatus
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.Messaging
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.inventory.testInventory
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.infrastructure.payments.EventSourcedRefundRepository
import io.dfox.commerce.infrastructure.payments.paid
import io.dfox.commerce.infrastructure.payments.refundFailingCard
import io.dfox.commerce.infrastructure.payments.sent
import io.dfox.commerce.infrastructure.payments.succeedingCard
import io.dfox.commerce.infrastructure.payments.webhooks
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.infrastructure.sales.order.EventSourcedOrderRepository
import io.dfox.commerce.infrastructure.messaging.salesTranslator
import io.dfox.commerce.service.inventory.InventoryService
import io.dfox.commerce.service.payments.RefundService
import io.dfox.commerce.service.payments.RefundServiceError
import io.dfox.commerce.service.sales.order.ReturnServiceError.OrderRefused
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.uuid.Uuid
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration
import kotlin.time.Instant
import io.dfox.commerce.infrastructure.messaging.storeIn
import io.dfox.commerce.infrastructure.inventory.EventSourcedRestockRepository

/**
 * Returns are choreographed, so these tests wire the three contexts together as Dependencies does,
 * and decide when the subscriptions run, with runUntilSettled
 */
class ReturnServiceTest {

    private val servers = TestServers(partitions = 1, retryDelay = Duration.ZERO)

    @AfterTest
    fun closeServers() = servers.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val lamp = ProductId.random()
    private val webhooks = servers.webhooks()
    private val processor = FakePaymentProcessor(storeIn(webhooks), servers.store) { at }
    private val serviceLog = RecordingServiceLog()
    private val unreachable = UnreachablePaymentProcessor(processor, down = false)

    // A failed event can be tried again straight away, so runUntilSettled doesn't have to wait
    private val salesLog = servers.log(TopicSpecs.sales)
    private val inventoryLog = servers.log(TopicSpecs.inventory)
    private val paymentsLog = servers.log(TopicSpecs.payments)
    private val ordersLog = servers.log(TopicSpecs.orders)
    private val orderRepository = EventSourcedOrderRepository(storeIn(ordersLog), servers.store)

    // Translated once, whichever generation reads sales, so sales holds each event once
    private val salesFromOrders = salesTranslator("sales-from-orders", ordersLog, salesLog, OrderEvent.Companion::integrationEventFor)
    private val inventory = servers.testInventory(restocks = EventSourcedRestockRepository(storeIn(inventoryLog), servers.store))

    private val service = ReturnService(orderRepository, serviceLog) { at }
    private val inventoryService = InventoryService(inventory, serviceLog) { at }
    private val refundService = RefundService(unreachable, EventSourcedRefundRepository(storeIn(paymentsLog), servers.store), serviceLog)

    /**
     * Every subscription that takes part in a return. A new [generation] makes new consumer groups,
     * which start from the beginning of each log.
     */
    private fun messaging(generation: String = "") =
        Messaging(
            subscriptions = listOf(
                salesFromOrders,
                Subscription("inventory-from-sales$generation", salesLog, serviceLog) { inventoryService.handle(it) },
                Subscription("payments-from-sales$generation", salesLog, serviceLog) { refundService.handle(it) },
                Subscription("sales-from-inventory$generation", inventoryLog, serviceLog) { service.handle(it) },
                Subscription("sales-from-payments$generation", paymentsLog, serviceLog) { service.handle(it) }
            ),
            deadLetters = servers.deadLetterRepository()
        )

    private val running = messaging()

    /** Can't be reached while [down], as if the processor were having an outage */
    private class UnreachablePaymentProcessor(
        private val delegate: PaymentProcessor,
        var down: Boolean
    ) : PaymentProcessor by delegate {

        override suspend fun refund(
            captureId: String,
            amount: Money,
            reference: String,
            idempotencyKey: String
        ): Result<Refund, PaymentError> =
            if (down) Err(PaymentUnavailable) else delegate.refund(captureId, amount, reference, idempotencyKey)
    }

    /**
     * Saves the first event it's given twice, as if a copy of the same request had saved it just
     * before, so the request itself finds the order has changed
     */
    private class TwinSavedFirstOrderRepository(private val delegate: OrderRepository) : OrderRepository by delegate {
        private var raced = false

        override suspend fun save(event: OrderEvent): Result<Unit, OrderRepositoryError> {
            if (!raced) {
                raced = true
                delegate.save(event).unwrap()
            }
            return delegate.save(event)
        }
    }

    // An order for 3 lamps at $10.00, paid with [method]
    private suspend fun placeOrder(method: PaymentMethod = succeedingCard): OrderId {
        val capture = processor.paid(Money.usd(3000).unwrap(), method)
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

    private suspend fun refunds() = webhooks.sent().filterIsInstance<PaymentRefunded>()

    @Test
    fun testStartingAReturnOnlyRecordsItAndTheOtherContextsFinishIt() = runBlocking {
        val orderId = placeOrder()

        val order = service.startReturn(orderId, Uuid.random(), mapOf(lamp to 2)).unwrap()

        assertEquals(ReturnStatus.Started, order.returns.single().status)
        assertEquals(null, inventory.findItem(lamp))

        running.runUntilSettled()

        assertEquals(ReturnStatus.Refunded(refunds().single().refundId), statusOf(orderId))
        assertEquals(Money.usd(2000).unwrap(), refunds().single().amount)
        assertEquals(2, inventory.findItem(lamp)?.onHand)
    }

    @Test
    fun testAReturnWaitsForAnUnavailableProcessorAndFinishesWhenItIsBack() = runBlocking {
        val orderId = placeOrder()
        unreachable.down = true
        val _ = service.startReturn(orderId, Uuid.random(), mapOf(lamp to 1)).unwrap()

        running.runUntilSettled()

        assertEquals(ReturnStatus.Restocked, statusOf(orderId))
        val payments = running.findStatus().subscriptions.single { it.name == "payments-from-sales" }
        assertEquals(1, payments.backlog)
        assertEquals(RefundServiceError.PaymentRefused(PaymentUnavailable).toString(), payments.lastError)

        unreachable.down = false
        running.runUntilSettled()

        assertEquals(ReturnStatus.Refunded(refunds().single().refundId), statusOf(orderId))
        assertEquals(1, inventory.findItem(lamp)?.onHand)
    }

    @Test
    fun testEveryEventDeliveredAgainChangesNothing() = runBlocking {
        val orderId = placeOrder()
        val _ = service.startReturn(orderId, Uuid.random(), mapOf(lamp to 2)).unwrap()
        running.runUntilSettled()

        // As if every group's place were lost, so every event is handled again
        messaging(generation = "-again").runUntilSettled()

        assertEquals(1, refunds().size)
        assertEquals(2, inventory.findItem(lamp)?.onHand)
        assertEquals(ReturnStatus.Refunded(refunds().single().refundId), statusOf(orderId))
    }

    @Test
    fun testAnEventForAStepTheReturnHasntReachedIsRefusedSoItsTriedAgainRatherThanDropped() = runBlocking {
        val orderId = placeOrder()
        val returnId = service.startReturn(orderId, Uuid.random(), mapOf(lamp to 1)).unwrap().returns.single().id
        val early = RefundSucceeded(returnId.toString(), "re_1", Money.usd(1000).unwrap())

        assertEquals(Err(OrderRefused(UnexpectedReturnStatus(returnId, ReturnStatus.Started))), service.handle(early))
        assertEquals(ReturnStatus.Started, statusOf(orderId))

        service.handle(StockRestocked(RestockId(returnId.value))).unwrap()

        assertEquals(Ok(Unit), service.handle(early))
        assertEquals(ReturnStatus.Refunded("re_1"), statusOf(orderId))
        // Once it has moved past a step, an event for it was handled before, so it's left alone
        assertEquals(Ok(Unit), service.handle(StockRestocked(RestockId(returnId.value))))
    }

    @Test
    fun testARefusedRefundEndsTheReturnForAPersonToSortOut() = runBlocking {
        val orderId = placeOrder(refundFailingCard)
        val _ = service.startReturn(orderId, Uuid.random(), mapOf(lamp to 1)).unwrap()

        running.runUntilSettled()

        assertEquals(ReturnStatus.RefundFailed, statusOf(orderId))
        assertEquals(1, inventory.findItem(lamp)?.onHand)
    }

    @Test
    fun testTheOrderRefusesMoreThanCanComeBack() = runBlocking {
        val orderId = placeOrder()
        val _ = service.startReturn(orderId, Uuid.random(), mapOf(lamp to 2)).unwrap()

        val error = OrderRefused(ReturnExceedsPurchase(lamp, returnable = 1, requested = 2))
        assertEquals(error, service.startReturn(orderId, Uuid.random(), mapOf(lamp to 2)).getError())
        assertEquals(error, serviceLog.errors.last())
        assertEquals(1, assertNotNull(orderRepository.findById(orderId)).returns.size)
    }

    @Test
    fun testARequestSentAgainReturnsTheOrderWithoutStartingASecondReturn() = runBlocking {
        val orderId = placeOrder()
        val requestId = Uuid.random()
        val first = service.startReturn(orderId, requestId, mapOf(lamp to 1)).unwrap()

        // As if the first answer were lost, and the request sent again
        val again = service.startReturn(orderId, requestId, mapOf(lamp to 1)).unwrap()

        assertEquals(first.returns, again.returns)
        assertEquals(emptyList(), serviceLog.errors)
        running.runUntilSettled()
        assertEquals(1, refunds().size)
        assertEquals(1, inventory.findItem(lamp)?.onHand)
    }

    @Test
    fun testTwoCopiesOfARequestSentAtOnceBothReturnTheOrderWithOneReturn() = runBlocking {
        val orderId = placeOrder()
        val racing = ReturnService(TwinSavedFirstOrderRepository(orderRepository), serviceLog) { at }

        val order = racing.startReturn(orderId, Uuid.random(), mapOf(lamp to 1)).unwrap()

        assertEquals(1, order.returns.size)
        assertEquals(order.returns, assertNotNull(orderRepository.findById(orderId)).returns)
        assertEquals(emptyList(), serviceLog.errors)
    }

    @Test
    fun testARequestSentAgainWithOtherItemsIsRefused() = runBlocking {
        val orderId = placeOrder()
        val requestId = Uuid.random()
        val order = service.startReturn(orderId, requestId, mapOf(lamp to 1)).unwrap()

        assertEquals(
            OrderRefused(ReturnRequestReused(order.returns.single().id)),
            service.startReturn(orderId, requestId, mapOf(lamp to 2)).getError()
        )
        assertEquals(1, assertNotNull(orderRepository.findById(orderId)).returns.size)
    }

    @Test
    fun testAnUnknownOrderIsReported() = runBlocking {
        val orderId = OrderId.random()

        assertEquals(OrderRefused(OrderNotFound(orderId)), service.startReturn(orderId, Uuid.random(), mapOf(lamp to 1)).getError())
    }
}
