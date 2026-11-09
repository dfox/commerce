package io.dfox.commerce.service.sales.order

import com.github.michaelbull.result.*
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.inventory.RestockId
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderError
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.order.OrderId
import io.dfox.commerce.domain.sales.order.OrderNotFound
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.domain.sales.order.OrderReturn
import io.dfox.commerce.domain.sales.order.ReturnId
import io.dfox.commerce.domain.sales.order.ReturnStatus
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.CaptureNotFound
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.eventFlow
import io.dfox.commerce.service.now
import io.dfox.commerce.service.sales.order.ReturnServiceError.InventoryRefused
import io.dfox.commerce.service.sales.order.ReturnServiceError.OrderRefused
import io.dfox.commerce.service.sales.order.ReturnServiceError.PaymentRefused
import io.dfox.commerce.service.sales.order.ReturnServiceError.ReturnsResumeFailed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.time.Instant

/**
 * Takes a return through its steps: the order accepts it, the stock takes the items back, and the
 * processor refunds the money. The three share no transaction, so the order records each step
 * once it has really happened, and a return can be continued from whatever the order last
 * recorded. Every step is safe to repeat: the stock refuses the same return twice, and the refund
 * is keyed by the return.
 */
class ReturnService(
    private val orderRepository: OrderRepository,
    private val inventoryRepository: InventoryRepository,
    private val paymentProcessor: PaymentProcessor,
    private val clock: () -> Instant = ::now
) {
    private val _errors = eventFlow<ReturnServiceError>()

    val errors: SharedFlow<ReturnServiceError> = _errors.asSharedFlow()

    private val _serviceEvents = eventFlow<ReturnServiceEvent>()

    val serviceEvents: SharedFlow<ReturnServiceEvent> = _serviceEvents.asSharedFlow()

    /**
     * Starts a return of [quantities] of each product and takes it as far as it can go now. Only
     * the order refusing the return is an error. Once it has started, a step that can't happen now,
     * such as a refund while the processor is unavailable, is published and left for
     * [resumeReturns], and the order is returned as it stands.
     */
    suspend fun startReturn(orderId: OrderId, quantities: Map<ProductId, Int>): Result<Order, ReturnServiceError> =
        findOrder(orderId)
            .andThen { order ->
                val returnId = ReturnId.random()
                record(order) { it.startReturn(returnId, quantities, clock()) }
                    .map { started ->
                        continueReturn(started, returnId).getOrElse { error ->
                            val _ = _errors.tryEmit(error)
                            orderRepository.findById(orderId) ?: started
                        }
                    }
            }
            .publishError()

    /**
     * Continues every return that stopped part way, such as when the processor was unavailable or
     * the server stopped. A step that still can't happen is published, and the next run tries
     * again. What happened is published as well as returned.
     */
    suspend fun resumeReturns(): List<ServiceEvent> {
        val at = clock()
        return try {
            val unfinished = orderRepository.findAll().flatMap { order ->
                order.unfinishedReturns.map { orderReturn -> order.id to orderReturn.id }
            }
            val finished = unfinished.count { (orderId, returnId) -> resume(orderId, returnId) }
            val resumed = if (unfinished.isNotEmpty()) listOf(ReturnsResumed(at, unfinished.size, finished)) else emptyList()
            resumed.forEach { event ->
                val _ = _serviceEvents.tryEmit(event)
            }
            resumed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failed = ReturnsResumeFailed(at, e)
            val _ = _errors.tryEmit(failed)
            listOf(failed)
        }
    }

    private fun <T> Result<T, ReturnServiceError>.publishError(): Result<T, ReturnServiceError> =
        onErr { error -> _errors.tryEmit(error) }

    private suspend fun findOrder(orderId: OrderId): Result<Order, ReturnServiceError> =
        orderRepository.findById(orderId).toResultOr { OrderRefused(OrderNotFound(orderId)) }

    /** Whether the return got to the end. Each run reads the order afresh, since another may have moved it on. */
    private suspend fun resume(orderId: OrderId, returnId: ReturnId): Boolean =
        findOrder(orderId)
            .andThen { order -> continueReturn(order, returnId) }
            .onErr { error -> _errors.tryEmit(error) }
            .mapBoth(
                success = { order -> order.findReturn(returnId)?.isFinished == true },
                failure = { false }
            )

    /** Takes the return's next steps until it finishes, or until one can't happen now */
    private suspend fun continueReturn(order: Order, returnId: ReturnId): Result<Order, ReturnServiceError> {
        val orderReturn = order.findReturn(returnId)
            ?: throw IllegalStateException("Order ${order.id} has no return $returnId to continue")
        val next = when (orderReturn.status) {
            ReturnStatus.Started -> restock(order, orderReturn)
            ReturnStatus.Restocked -> refund(order, orderReturn)
            is ReturnStatus.Refunded, ReturnStatus.RefundFailed -> return Ok(order)
        }
        return next.andThen { moved -> continueReturn(moved, returnId) }
    }

    /**
     * Puts the items back in stock, and records it. If they're already back, a repeated run did it
     * before it could be recorded, so it's recorded now.
     */
    private suspend fun restock(order: Order, orderReturn: OrderReturn): Result<Order, ReturnServiceError> =
        inventoryRepository
            .returnStock(
                // A return's restock is named after the return, so the same return can't restock twice
                restockId = RestockId(orderReturn.id.value),
                quantities = orderReturn.lines.associate { line -> line.productId to line.quantity },
                at = clock()
            )
            .recoverIf({ error -> error is StockAlreadyReturned }) { }
            .mapError(::InventoryRefused)
            .andThen { record(order) { it.recordRestocked(orderReturn.id, clock()) } }

    /**
     * Refunds through the payment that took the order's money, and records the outcome. The key is
     * the return's, so a refund repeated after a failure can't pay out twice. Only being unavailable
     * is worth trying again. A refusal ends the return, for a person to sort out.
     */
    private suspend fun refund(order: Order, orderReturn: OrderReturn): Result<Order, ReturnServiceError> =
        paymentProcessor
            .refund(
                captureId = order.captureId,
                amount = orderReturn.amount,
                reference = orderReturn.id.toString(),
                idempotencyKey = "${orderReturn.id}:refund"
            )
            .mapBoth(
                success = { refund -> record(order) { it.recordRefunded(orderReturn.id, refund.id, clock()) } },
                failure = { error ->
                    when (error) {
                        is RefundRefused -> record(order) { it.recordRefundFailed(orderReturn.id, clock()) }
                        PaymentUnavailable -> Err(PaymentRefused(error))
                        // The order paid through this capture, and refunds only what it returns
                        is CaptureNotFound, is RefundExceedsCapture, is PaymentDeclined, is InvalidPaymentMethod,
                        is AuthorizationNotFound, is AuthorizationClosed ->
                            throw IllegalStateException("Could not refund return ${orderReturn.id}: $error")
                    }
                }
            )

    /** Saves what [decide] returns. A version conflict means another run moved the order on first. */
    private suspend fun record(
        order: Order,
        decide: (Order) -> Result<OrderEvent, OrderError>
    ): Result<Order, ReturnServiceError> =
        decide(order)
            .andThen { event -> orderRepository.save(event).map { order.applyEvent(event) } }
            .mapError(::OrderRefused)
}
