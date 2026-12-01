package io.dfox.commerce.service.sales.order

import com.github.michaelbull.result.*
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.payments.published.RefundRejected
import io.dfox.commerce.domain.payments.published.RefundSucceeded
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderError
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.order.OrderNotFound
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.domain.sales.order.OrderVersionConflict
import io.dfox.commerce.domain.sales.order.ReturnAlreadyStarted
import io.dfox.commerce.domain.sales.order.ReturnStatus
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.now
import io.dfox.commerce.service.sales.order.ReturnServiceError.OrderRefused
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Sales' part in returns. Nothing coordinates a return: the order accepts it and publishes that,
 * inventory takes the items back and says so, and payments refunds and says so. This service
 * records each of those on the order as it hears of it, and the order publishes what comes next.
 * Every event can arrive twice, so a step that's already recorded is left alone.
 *
 * @param orderRepository where orders are saved
 * @param serviceLog where errors are reported
 * @param clock the time, which tests set
 */
class ReturnService(
    private val orderRepository: OrderRepository,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now
) {
    /**
     * Starts a return of [quantities] of each product, which publishes it for inventory. The rest
     * happens as the other contexts react, so the order comes back with the return just started.
     * [requestId] is the caller's key for the request, so sending it again, such as after a
     * timeout, returns the order rather than starting a second return. If the order changed while
     * the command was being handled, it's handled once more on the order as it is now, so a copy of
     * the request sent at the same time finds the return its twin started.
     *
     * @param orderId the order
     * @param requestId the caller's key for the request
     * @param quantities how many of each product come back
     * @return the order with the return started, or a [ReturnServiceError] saying why it can't be
     */
    suspend fun startReturn(
        orderId: OrderId,
        requestId: Uuid,
        quantities: Map<ProductId, Int>
    ): Result<Order, ReturnServiceError> =
        tryStartReturn(orderId, requestId, quantities)
            .orElse { error ->
                if (error is OrderRefused && error.error is OrderVersionConflict) {
                    tryStartReturn(orderId, requestId, quantities)
                }
                else {
                    Err(error)
                }
            }
            .publishError()

    /**
     * Records that inventory took a return's items back, which asks payments for the refund. Sales
     * names a return's restock after the return, so a restock that isn't a return's is someone
     * else's, and left alone.
     *
     * @param event inventory's event
     * @return nothing if it's handled, or left alone, or [ReturnServiceError.OrderRefused] if the
     * return hasn't reached that step yet, or the order changed meanwhile, so the event is handled
     * again later
     */
    suspend fun handle(event: InventoryIntegrationEvent): Result<Unit, ReturnServiceError> =
        when (event) {
            is StockRestocked ->
                advance(
                    returnId = ReturnId(event.restockId.value),
                    from = ReturnStatus.Started
                ) { order, returnId ->
                    order.recordRestocked(returnId, clock())
                }
        }.publishError()

    /**
     * Records that payments refunded a return, or couldn't. A refund whose reference isn't a return
     * isn't sales', and is left alone.
     *
     * @param event payments' event
     * @return nothing if it's handled, or left alone, or [ReturnServiceError.OrderRefused] if the
     * return hasn't reached that step yet, or the order changed meanwhile, so the event is handled
     * again later
     */
    suspend fun handle(event: PaymentsIntegrationEvent): Result<Unit, ReturnServiceError> =
        ReturnId.of(event.reference).mapBoth(
            success = { returnId ->
                advance(returnId, from = ReturnStatus.Restocked) { order, id ->
                    when (event) {
                        is RefundSucceeded -> order.recordRefunded(id, event.refundId, clock())
                        is RefundRejected -> order.recordRefundFailed(id, clock())
                    }
                }
            },
            failure = { Ok(Unit) }
        ).publishError()

    /** Starts the return on the order as it is now, or finds it started already by the same request */
    private suspend fun tryStartReturn(
        orderId: OrderId,
        requestId: Uuid,
        quantities: Map<ProductId, Int>
    ): Result<Order, ReturnServiceError> =
        orderRepository.findById(orderId)
            .toResultOr { OrderRefused(OrderNotFound(orderId)) }
            .andThen { order ->
                val returnId = order.returnIdFor(requestId)
                record(order) { it.startReturn(returnId, quantities, clock()) }
                    .recoverIf({ error -> error == OrderRefused(ReturnAlreadyStarted(returnId)) }) { order }
            }

    /** Reports the error, if there is one, to the service log */
    private suspend fun <T> Result<T, ReturnServiceError>.publishError(): Result<T, ReturnServiceError> =
        onErr { error -> serviceLog.recordError(error) }

    /**
     * Records the return's next step, if it's at [from]. One that has moved past it was handled
     * before, and one that isn't on any order isn't sales'. One that hasn't reached it yet is
     * refused as the order refuses it, so the event is tried again rather than dropped, and becomes
     * a dead letter if the return never gets there. A version conflict is returned too, so the
     * event is handled again.
     */
    private suspend fun advance(
        returnId: ReturnId,
        from: ReturnStatus,
        decide: (Order, ReturnId) -> Result<OrderEvent, OrderError>
    ): Result<Unit, ReturnServiceError> {
        val order = orderRepository.findByReturn(returnId) ?: return Ok(Unit)
        if (order.findReturn(returnId)?.status?.isPast(from) == true) {
            return Ok(Unit)
        }
        return record(order) { decide(it, returnId) }.map { }
    }

    /** Saves what [decide] returns, which publishes what other contexts should hear of it */
    private suspend fun record(
        order: Order,
        decide: (Order) -> Result<OrderEvent, OrderError>
    ): Result<Order, ReturnServiceError> =
        decide(order)
            .andThen { event -> orderRepository.save(event).map { order.applyEvent(event) } }
            .mapError(::OrderRefused)
}
