package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.OrderId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import java.util.UUID
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlin.uuid.toKotlinUuid
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.domain.sales.published.SalesLine

/**
 * What was bought, as it was at the time, so that later changes to the product don't alter it. It
 * keeps every translation, so that it can be shown in any language afterwards.
 */
data class OrderLine(
    val productId: ProductId,
    val sku: Sku,
    val translations: ProductTranslations,
    val quantity: Int,
    val unitPrice: Money
) {
    init {
        if (quantity < 1) {
            throw IllegalArgumentException("Invalid quantity: $quantity")
        }
    }

    val lineTotal: Money
        get() = unitPrice * quantity
}

/**
 * A completed purchase. An order's ID is the ID of the checkout that it came from. [captureId] is
 * the payment that took its money, and [returns] are the items that have come back since, in the
 * order they were started.
 */
@ConsistentCopyVisibility
data class Order private constructor(
    val id: OrderId,
    val version: Int,
    val cartId: CartId,
    val placedAt: Instant,
    val lines: List<OrderLine>,
    val captureId: String,
    val returns: List<OrderReturn>
) {
    init {
        if (lines.isEmpty()) {
            throw IllegalArgumentException("Order has no lines: $id")
        }
    }

    val total: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)

    /** What has gone back to the card, which is zero until a refund is made */
    val refunded: Money
        get() = returns
            .filter { it.status is ReturnStatus.Refunded }
            .map { it.amount }
            .fold(Money.zero(total.currency), Money::plus)

    /** Returns that a step is still due for, which can be continued from where they stopped */
    val unfinishedReturns: List<OrderReturn>
        get() = returns.filterNot { it.isFinished }

    companion object {
        fun place(id: OrderId, cartId: CartId, lines: List<OrderLine>, captureId: String, placedAt: Instant) =
            OrderPlaced(
                orderId = id,
                createdAt = placedAt,
                cartId,
                lines,
                captureId
            )

        fun applyPlaced(event: OrderPlaced) =
            Order(
                id = event.orderId,
                version = 0,
                cartId = event.cartId,
                placedAt = event.createdAt,
                lines = event.lines,
                event.captureId,
                returns = emptyList()
            )

        /**
         * An order a store kept, from the properties of one it saved. Only stores may call this
         * (enforced by SourceRulesTest), since everything else changes an order through its events.
         */
        fun restore(
            id: OrderId,
            version: Int,
            cartId: CartId,
            placedAt: Instant,
            lines: List<OrderLine>,
            captureId: String,
            returns: List<OrderReturn>
        ): Order {
            if (version < 0) {
                throw IllegalArgumentException("Invalid version: $version")
            }
            return Order(
                id,
                version,
                cartId,
                placedAt,
                lines,
                captureId,
                returns
            )
        }
    }

    /**
     * How many of the product can still come back. Every return counts, even one whose refund
     * failed, because its items came back anyway.
     */
    fun returnableQuantity(productId: ProductId): Int {
        val bought = lines.filter { it.productId == productId }.sumOf { it.quantity }
        val returned = returns.flatMap { it.lines }.filter { it.productId == productId }.sumOf { it.quantity }
        return bought - returned
    }

    fun findReturn(returnId: ReturnId): OrderReturn? = returns.find { it.id == returnId }

    /**
     * What the other contexts hear of [event], which this order has just applied, or null if it's
     * nothing they need. A return's restock is named after the return, so inventory can't take the
     * same return back twice.
     */
    fun integrationEventFor(event: OrderEvent): SalesIntegrationEvent? =
        when (event) {
            is OrderPlaced ->
                SaleRecorded(
                    orderId = id,
                    lines = lines.map { line -> SalesLine(line.productId, line.quantity, line.lineTotal) },
                    total
                )
            is ReturnStarted ->
                ReturnAccepted(
                    orderId = id,
                    event.returnId,
                    restockId = RestockId(event.returnId.value),
                    lines = event.lines.toSalesLines()
                )
            is ReturnRestocked ->
                RefundRequested(
                    orderId = id,
                    event.returnId,
                    captureId,
                    amount = (findReturn(event.returnId) ?: throw IllegalStateException("No return ${event.returnId}")).amount
                )
            is ReturnRefunded ->
                RefundIssued(
                    orderId = id,
                    event.returnId,
                    lines = event.lines.toSalesLines(),
                    event.amount
                )
            is ReturnRefundFailed -> null
        }

    private fun List<ReturnLine>.toSalesLines(): List<SalesLine> =
        map { line -> SalesLine(line.productId, line.quantity, line.lineTotal) }

    /**
     * The ID of the return that the request [requestId] starts on this order. The same request
     * always gets the same one, so a request that's sent again is recognised, and another order's
     * request can't get it, so a caller can't reuse another order's return.
     */
    fun returnIdFor(requestId: Uuid): ReturnId =
        ReturnId(UUID.nameUUIDFromBytes("$id:$requestId".toByteArray()).toKotlinUuid())

    /**
     * Accepts a return of [quantities] of each product under [returnId], refunded at the prices
     * this order paid. A return already started under [returnId] is refused with
     * [ReturnAlreadyStarted] if it has the same items, as when a request is sent again, and with
     * [ReturnRequestReused] if not. Otherwise the first problem found is reported.
     */
    fun startReturn(
        returnId: ReturnId,
        quantities: Map<ProductId, Int>,
        at: Instant
    ): Result<OrderEvent, OrderError> {
        val started = findReturn(returnId)
        if (started != null) {
            val sameItems = started.lines.associate { it.productId to it.quantity } == quantities
            return Err(if (sameItems) ReturnAlreadyStarted(returnId) else ReturnRequestReused(returnId))
        }
        if (quantities.isEmpty()) {
            return Err(NothingToReturn(id))
        }
        val problem = quantities.entries.firstNotNullOfOrNull { (productId, quantity) ->
            problemReturning(productId, quantity)
        }
        return if (problem != null) {
            Err(problem)
        }
        else {
            Ok(
                ReturnStarted(
                    orderId = id,
                    sequenceNumber = version + 1,
                    createdAt = at,
                    returnId,
                    lines = quantities.map { (productId, quantity) ->
                        ReturnLine(productId, quantity, unitPrice = lineFor(productId).unitPrice)
                    }
                )
            )
        }
    }

    /** Records that the return's items are back in stock, which follows starting it */
    fun recordRestocked(returnId: ReturnId, at: Instant): Result<OrderEvent, OrderError> =
        returnAt(returnId, ReturnStatus.Started).map {
            ReturnRestocked(
                orderId = id,
                sequenceNumber = version + 1,
                createdAt = at,
                returnId
            )
        }

    /** Records that the return's money went back to the card, which follows restocking it */
    fun recordRefunded(returnId: ReturnId, refundId: String, at: Instant): Result<OrderEvent, OrderError> =
        returnAt(returnId, ReturnStatus.Restocked).map { orderReturn ->
            ReturnRefunded(
                orderId = id,
                sequenceNumber = version + 1,
                createdAt = at,
                returnId,
                refundId,
                lines = orderReturn.lines
            )
        }

    /** Records that the processor refused the refund for good, which follows restocking it */
    fun recordRefundFailed(returnId: ReturnId, at: Instant): Result<OrderEvent, OrderError> =
        returnAt(returnId, ReturnStatus.Restocked).map {
            ReturnRefundFailed(
                orderId = id,
                sequenceNumber = version + 1,
                createdAt = at,
                returnId
            )
        }

    fun applyEvent(event: OrderEvent): Order {
        if (event.orderId != id) {
            throw IllegalStateException(
                "Event belongs to another order: " +
                "Order: $id, " +
                "Event order: ${event.orderId}"
            )
        }
        if (event.sequenceNumber != version + 1) {
            throw IllegalStateException(
                "Invalid sequence number: " +
                "Version: $version, " +
                "SequenceNumber: ${event.sequenceNumber}"
            )
        }
        return when (event) {
            is OrderPlaced ->
                throw IllegalStateException("Cannot apply OrderPlaced to existing order")
            is ReturnStarted -> applyReturnStarted(event)
            is ReturnRestocked ->
                moveReturn(event.returnId, from = ReturnStatus.Started, to = ReturnStatus.Restocked)
            is ReturnRefunded ->
                moveReturn(event.returnId, from = ReturnStatus.Restocked, to = ReturnStatus.Refunded(event.refundId))
            is ReturnRefundFailed ->
                moveReturn(event.returnId, from = ReturnStatus.Restocked, to = ReturnStatus.RefundFailed)
        }
    }

    private fun applyReturnStarted(event: ReturnStarted): Order {
        if (findReturn(event.returnId) != null) {
            throw IllegalStateException("Return already started: ${event.returnId}")
        }
        event.lines.forEach { line ->
            if (line.quantity > returnableQuantity(line.productId)) {
                throw IllegalStateException("Returns more of ${line.productId} than can come back")
            }
        }
        return copy(
            version = version + 1,
            returns = returns + OrderReturn(event.returnId, event.lines, startedAt = event.createdAt, ReturnStatus.Started)
        )
    }

    private fun moveReturn(returnId: ReturnId, from: ReturnStatus, to: ReturnStatus): Order {
        val current = findReturn(returnId)?.status
        if (current != from) {
            throw IllegalStateException("Return $returnId is $current, not $from")
        }
        return copy(
            version = version + 1,
            returns = returns.map { orderReturn ->
                if (orderReturn.id == returnId) orderReturn.copy(status = to) else orderReturn
            }
        )
    }

    /** The return, if it's at [status], which is the step before the one being recorded */
    private fun returnAt(returnId: ReturnId, status: ReturnStatus): Result<OrderReturn, OrderError> {
        val orderReturn = findReturn(returnId) ?: return Err(ReturnNotFound(returnId))
        return if (orderReturn.status == status) Ok(orderReturn) else Err(UnexpectedReturnStatus(returnId, orderReturn.status))
    }

    private fun problemReturning(productId: ProductId, quantity: Int): OrderError? {
        val returnable = returnableQuantity(productId)
        return when {
            quantity < 1 -> InvalidReturnQuantity(productId, quantity)
            lines.none { it.productId == productId } -> ProductNotInOrder(productId)
            quantity > returnable -> ReturnExceedsPurchase(productId, returnable, requested = quantity)
            else -> null
        }
    }

    /** Products appear on one line each, because a cart holds each product once */
    private fun lineFor(productId: ProductId): OrderLine =
        lines.single { it.productId == productId }
}
