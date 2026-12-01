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
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.published.Sku

/**
 * Some of one product that was bought, as it was at the time, so that later changes to the product
 * don't alter it.
 *
 * @property productId the product
 * @property sku its SKU then
 * @property translations its text then, in every language, so that it can be shown in any language
 * afterwards
 * @property quantity how many
 * @property unitPrice what the shopper paid for each
 * @property photo its main photo then, or null if it had none. A photo is never deleted, so it can
 * always be shown.
 */
data class OrderLine(
    val productId: ProductId,
    val sku: Sku,
    val translations: ProductTranslations,
    val quantity: Int,
    val unitPrice: Money,
    val photo: PhotoId?
) {
    init {
        if (quantity < 1) {
            throw IllegalArgumentException("Invalid quantity: $quantity")
        }
    }

    /** What the line cost */
    val lineTotal: Money
        get() = unitPrice * quantity
}

/**
 * A completed purchase, and what has come back from it since. An order's ID is the ID of the
 * checkout that it came from.
 *
 * @property id the order's ID
 * @property version the sequence number of its latest event
 * @property cartId the cart it was bought from
 * @property placedAt when it was placed
 * @property lines what was bought
 * @property captureId the payment that took its money, which a refund goes back through
 * @property returns the items that have come back since, in the order they were started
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

    /** What the shopper paid */
    val total: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)

    /** What has gone back to the card, which is zero until a refund is made */
    val refunded: Money
        get() = returns
            .filter { it.status is ReturnStatus.Refunded }
            .map { it.amount }
            .fold(Money.zero(total.currency), Money::plus)

    /** Makes orders, from their events or from what a store kept */
    companion object {
        /**
         * Places an order for a checkout that was paid for.
         *
         * @param id the order's ID, which is the checkout's
         * @param cartId the cart it was bought from
         * @param lines what was bought
         * @param captureId the payment that took its money
         * @param placedAt when it was placed
         * @return the event that places it, for the repository to save
         */
        fun place(
            id: OrderId,
            cartId: CartId,
            lines: List<OrderLine>,
            captureId: String,
            placedAt: Instant
        ): OrderPlaced =
            OrderPlaced(
                orderId = id,
                createdAt = placedAt,
                cartId,
                lines,
                captureId
            )

        /**
         * Turns an order's placing into the order.
         *
         * @param event the order's placing
         * @return the order, with no returns
         */
        fun applyPlaced(event: OrderPlaced): Order =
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
         * Rebuilds an order from its events, which is how a past version is loaded.
         *
         * @param events the order's events, from its placing, in order
         * @return the order as [events] leave it, or null if there are none
         * @throws IllegalStateException if the events don't start with [OrderPlaced] and follow on
         */
        fun replay(events: List<OrderEvent>): Order? {
            val first = events.firstOrNull() ?: return null
            if (first !is OrderPlaced) {
                throw IllegalStateException("History doesn't start with OrderPlaced: ${first.orderId}")
            }
            return events.drop(1).fold(applyPlaced(first), Order::applyEvent)
        }

        /**
         * Rebuilds an order that a store kept, from the properties of the one it saved. Only stores
         * may call this (enforced by SourceRulesTest), since everything else changes an order
         * through its events.
         *
         * @param id the order's ID
         * @param version the sequence number of its latest event
         * @param cartId the cart it was bought from
         * @param placedAt when it was placed
         * @param lines what was bought
         * @param captureId the payment that took its money
         * @param returns what has come back since
         * @return the order
         * @throws IllegalArgumentException if what was kept isn't a valid order, which only
         * corrupted state could cause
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
     * Counts how many of a product can still come back. Every return counts, even one whose refund
     * failed, because its items came back anyway.
     *
     * @param productId the product
     * @return how many were bought, less how many have come back
     */
    fun returnableQuantity(productId: ProductId): Int {
        val bought = lines.filter { it.productId == productId }.sumOf { it.quantity }
        val returned = returns.flatMap { it.lines }.filter { it.productId == productId }.sumOf { it.quantity }
        return bought - returned
    }

    /**
     * Finds one of the order's returns.
     *
     * @param returnId the return
     * @return the return, or null if the order doesn't have it
     */
    fun findReturn(returnId: ReturnId): OrderReturn? = returns.find { it.id == returnId }

    /**
     * Makes the ID of the return that a request starts on this order. The same request always gets
     * the same one, so a request that's sent again is recognised, and another order's request can't
     * get it, so a caller can't reuse another order's return.
     *
     * @param requestId the caller's ID for the request
     * @return the return's ID
     */
    fun returnIdFor(requestId: Uuid): ReturnId =
        ReturnId(UUID.nameUUIDFromBytes("$id:$requestId".toByteArray()).toKotlinUuid())

    /**
     * Accepts a return, refunded at the prices this order paid. A return already started under
     * [returnId] is refused with [ReturnAlreadyStarted] if it has the same items, as when a request
     * is sent again, and with [ReturnRequestReused] if not. Otherwise the first problem found is
     * reported.
     *
     * @param returnId the return's ID, from [returnIdFor]
     * @param quantities how many of each product come back
     * @param at when it was accepted
     * @return the [OrderEvent] saying what changed, or an [OrderError] saying why it can't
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

    /**
     * Records that a return's items are back in stock, which follows starting it.
     *
     * @param returnId the return
     * @param at when they came back
     * @return the [OrderEvent] saying what changed, or an [OrderError] saying why it can't
     */
    fun recordRestocked(returnId: ReturnId, at: Instant): Result<OrderEvent, OrderError> =
        returnAt(returnId, ReturnStatus.Started).map { orderReturn ->
            ReturnRestocked(
                orderId = id,
                sequenceNumber = version + 1,
                createdAt = at,
                returnId,
                captureId,
                amount = orderReturn.amount
            )
        }

    /**
     * Records that a return's money went back to the card, which follows restocking it.
     *
     * @param returnId the return
     * @param refundId the payment processor's ID for the refund
     * @param at when it was refunded
     * @return the [OrderEvent] saying what changed, or an [OrderError] saying why it can't
     */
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

    /**
     * Records that the payment processor refused a return's refund for good, which follows
     * restocking it.
     *
     * @param returnId the return
     * @param at when it was refused
     * @return the [OrderEvent] saying what changed, or an [OrderError] saying why it can't
     */
    fun recordRefundFailed(returnId: ReturnId, at: Instant): Result<OrderEvent, OrderError> =
        returnAt(returnId, ReturnStatus.Restocked).map {
            ReturnRefundFailed(
                orderId = id,
                sequenceNumber = version + 1,
                createdAt = at,
                returnId
            )
        }

    /**
     * Applies one of the order's events, which is how it changes, both live and when its events are
     * replayed.
     *
     * @param event the event, which must be the order's next
     * @return the order after the event
     * @throws IllegalStateException if the event is another order's, isn't the next, or could only
     * come from a bug, such as returning more than was bought
     */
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
