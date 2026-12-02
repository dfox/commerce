package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.OrderId
import kotlin.test.assertNull
import com.github.michaelbull.result.getError
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import com.github.michaelbull.result.unwrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.uuid.Uuid
import kotlin.time.Instant
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductTranslations

class OrderTest {

    private val id = OrderId.random()
    private val cartId = CartId.random()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    private fun line(quantity: Int, price: Long) =
        OrderLine(
            productId = ProductId.random(),
            sku = sku("SKU"),
            translations = ProductTranslations.default("Lamp", "A description").unwrap(),
            quantity,
            unitPrice = Money.usd(price).unwrap(),
            photo = null
        )

    @Test
    fun `placing starts at sequence zero`() {
        assertEquals(
            0,
            Order.place(
                id,
                cartId,
                lines = listOf(line(1, 100)),
                captureId = "cap_test",
                placedAt = at
            ).sequenceNumber
        )
    }

    @Test
    fun `applies what was placed`() {
        val lines = listOf(line(2, 1000), line(3, 250))

        val placed = Order.place(
            id,
            cartId,
            lines,
            captureId = "cap_test",
            placedAt = at
        )
        val order = Order.applyPlaced(placed)

        assertEquals(id, order.id)
        assertEquals(cartId, order.cartId)
        assertEquals(at, order.placedAt)
        assertEquals(lines, order.lines)
        assertEquals(Money.usd(2000).unwrap(), order.lines[0].lineTotal)
        assertEquals(Money.usd(2750).unwrap(), order.total)
        assertEquals(Money.usd(2750).unwrap(), placed.total)
    }

    @Test
    fun `rejects an order with no lines`() {
        assertFailsWith<IllegalArgumentException> {
            Order.applyPlaced(
                Order.place(
                    id,
                    cartId,
                    lines = emptyList(),
                    captureId = "cap_test",
                    placedAt = at
                )
            )
        }
    }

    @Test
    fun `rejects a line with an invalid quantity`() {
        assertFailsWith<IllegalArgumentException> { line(0, 100) }
    }

    private val lamp = line(2, 1000)
    private val desk = line(1, 25000)
    private val returnId = ReturnId.random()

    // Version 0, with 2 lamps at $10.00 and a desk at $250.00
    private fun placed() =
        Order.applyPlaced(
            Order.place(
                id,
                cartId,
                lines = listOf(lamp, desk),
                captureId = "cap_test",
                placedAt = at
            )
        )

    // Version 1, returning 1 lamp
    private fun returning() =
        placed().let { order -> order.applyEvent(order.startReturn(returnId, mapOf(lamp.productId to 1), at).unwrap()) }

    @Test
    fun `starting a return refunds at the prices the order paid`() {
        val event = placed().startReturn(returnId, mapOf(lamp.productId to 2, desk.productId to 1), at).unwrap()

        assertEquals(
            ReturnStarted(
                orderId = id,
                sequenceNumber = 1,
                createdAt = at,
                returnId,
                lines = listOf(
                    ReturnLine(lamp.productId, quantity = 2, unitPrice = Money.usd(1000).unwrap()),
                    ReturnLine(desk.productId, quantity = 1, unitPrice = Money.usd(25000).unwrap())
                )
            ),
            event
        )
        assertEquals(Money.usd(27000).unwrap(), (event as ReturnStarted).amount)
    }

    @Test
    fun `a return is refused when it returns nothing or something that was not bought`() {
        val other = ProductId.random()

        assertEquals(NothingToReturn(id), placed().startReturn(returnId, emptyMap(), at).getError())
        assertEquals(ProductNotInOrder(other), placed().startReturn(returnId, mapOf(other to 1), at).getError())
        assertEquals(
            InvalidReturnQuantity(lamp.productId, 0),
            placed().startReturn(returnId, mapOf(lamp.productId to 0), at).getError()
        )
    }

    @Test
    fun `only what has not already come back can be returned`() {
        val order = returning()

        assertEquals(1, order.returnableQuantity(lamp.productId))
        assertEquals(
            ReturnExceedsPurchase(lamp.productId, returnable = 1, requested = 2),
            order.startReturn(ReturnId.random(), mapOf(lamp.productId to 2), at).getError()
        )
    }

    @Test
    fun `a return started again is recognised only with the same items`() {
        val order = returning()

        assertEquals(ReturnAlreadyStarted(returnId), order.startReturn(returnId, mapOf(lamp.productId to 1), at).getError())
        assertEquals(ReturnRequestReused(returnId), order.startReturn(returnId, mapOf(desk.productId to 1), at).getError())
    }

    @Test
    fun `a request gets the same return ID each time and no other orders one`() {
        val requestId = Uuid.random()
        val other = Order.applyPlaced(Order.place(OrderId.random(), CartId.random(), lines = listOf(lamp), captureId = "cap_other", placedAt = at))

        assertEquals(placed().returnIdFor(requestId), placed().returnIdFor(requestId))
        assertNotEquals(placed().returnIdFor(requestId), other.returnIdFor(requestId))
        assertNotEquals(placed().returnIdFor(requestId), placed().returnIdFor(Uuid.random()))
    }

    @Test
    fun `a return moves through its steps in order`() {
        val started = returning()
        val restocked = started.applyEvent(started.recordRestocked(returnId, at).unwrap())
        val refunded = restocked.applyEvent(restocked.recordRefunded(returnId, "re_1", at).unwrap())

        assertEquals(ReturnStatus.Started, started.findReturn(returnId)?.status)
        assertEquals(ReturnStatus.Restocked, restocked.findReturn(returnId)?.status)
        assertEquals(ReturnStatus.Refunded("re_1"), refunded.findReturn(returnId)?.status)
        assertEquals(3, refunded.version)
    }

    @Test
    fun `a step that is out of order is refused`() {
        val started = returning()

        assertEquals(
            UnexpectedReturnStatus(returnId, ReturnStatus.Started),
            started.recordRefunded(returnId, "re_1", at).getError()
        )
        assertEquals(ReturnNotFound(returnId), placed().recordRestocked(returnId, at).getError())
    }

    @Test
    fun `a returns steps come in order and both ways of ending are the end`() {
        val refunded = ReturnStatus.Refunded("re_1")

        assertEquals(true, ReturnStatus.Restocked.isPast(ReturnStatus.Started))
        assertEquals(true, refunded.isPast(ReturnStatus.Restocked))
        assertEquals(true, ReturnStatus.RefundFailed.isPast(ReturnStatus.Started))
        assertEquals(false, ReturnStatus.Started.isPast(ReturnStatus.Restocked))
        assertEquals(false, ReturnStatus.Restocked.isPast(ReturnStatus.Restocked))
        assertEquals(false, refunded.isPast(ReturnStatus.RefundFailed))
    }

    @Test
    fun `a refused refund ends the return but its items still count as returned`() {
        val started = returning()
        val restocked = started.applyEvent(started.recordRestocked(returnId, at).unwrap())
        val failed = restocked.applyEvent(restocked.recordRefundFailed(returnId, at).unwrap())

        assertEquals(ReturnStatus.RefundFailed, failed.findReturn(returnId)?.status)
        assertEquals(1, failed.returnableQuantity(lamp.productId))
        assertEquals(Money.zero(Money.USD), failed.refunded)
    }

    @Test
    fun `refunded adds up only the returns that were refunded`() {
        val started = returning()
        val restocked = started.applyEvent(started.recordRestocked(returnId, at).unwrap())
        val refunded = restocked.applyEvent(restocked.recordRefunded(returnId, "re_1", at).unwrap())

        assertEquals(Money.zero(Money.USD), restocked.refunded)
        assertEquals(Money.usd(1000).unwrap(), refunded.refunded)
    }

    @Test
    fun `apply event rejects a step that skips one or an event for another order`() {
        val started = returning()

        assertFailsWith<IllegalStateException> {
            started.applyEvent(ReturnRefundFailed(id, sequenceNumber = 2, createdAt = at, returnId))
        }
        assertFailsWith<IllegalStateException> {
            started.applyEvent(
                ReturnRestocked(
                    OrderId.random(),
                    sequenceNumber = 2,
                    createdAt = at,
                    returnId,
                    captureId = "cap_test",
                    amount = Money.usd(1000).unwrap()
                )
            )
        }
        assertNull(placed().findReturn(returnId))
    }

    @Test
    fun `publishes a sale with what each line cost`() {
        val placed = Order.place(id, cartId, lines = listOf(lamp, desk), captureId = "cap_test", placedAt = at)

        assertEquals(
            SaleRecorded(
                id,
                lines = listOf(
                    SalesLine(lamp.productId, 2, Money.usd(2000).unwrap()),
                    SalesLine(desk.productId, 1, Money.usd(25000).unwrap())
                ),
                total = Money.usd(27000).unwrap()
            ),
            OrderEvent.integrationEventFor(placed)
        )
    }

    @Test
    fun `publishes each step of a return for the context that takes the next one`() {
        val started = placed().startReturn(returnId, mapOf(lamp.productId to 1), at).unwrap()
        val returning = placed().applyEvent(started)
        val restocked = returning.recordRestocked(returnId, at).unwrap()
        val awaitingRefund = returning.applyEvent(restocked)
        val refunded = awaitingRefund.recordRefunded(returnId, "re_1", at).unwrap()
        val returnedLamp = SalesLine(lamp.productId, 1, Money.usd(1000).unwrap())

        assertEquals(
            ReturnAccepted(id, returnId, restockId = RestockId(returnId.value), lines = listOf(returnedLamp)),
            OrderEvent.integrationEventFor(started)
        )
        assertEquals(
            RefundRequested(id, returnId, captureId = "cap_test", amount = Money.usd(1000).unwrap()),
            OrderEvent.integrationEventFor(restocked)
        )
        assertEquals(
            RefundIssued(id, returnId, lines = listOf(returnedLamp), amount = Money.usd(1000).unwrap()),
            OrderEvent.integrationEventFor(refunded)
        )
    }

    @Test
    fun `replaying rebuilds the order from its events`() {
        val placed = Order.place(id, cartId, lines = listOf(lamp, desk), captureId = "cap_test", placedAt = at)
        val order = Order.applyPlaced(placed)
        val started = order.startReturn(returnId, mapOf(lamp.productId to 1), at).unwrap()

        assertEquals(order.applyEvent(started), Order.replay(listOf(placed, started)))
        assertNull(Order.replay(emptyList()))
    }

    @Test
    fun `replaying a history that does not start with the order being placed is a bug`() {
        val started = placed().startReturn(returnId, mapOf(lamp.productId to 1), at).unwrap()

        assertFailsWith<IllegalStateException> { Order.replay(listOf(started)) }
    }

    @Test
    fun `restoring a negative version is a bug`() {
        assertFailsWith<IllegalArgumentException> {
            Order.restore(
                id,
                version = -1,
                cartId,
                placedAt = at,
                lines = listOf(lamp),
                captureId = "cap_test",
                returns = emptyList()
            )
        }
    }

    @Test
    fun `apply event rejects a sequence number that is not the next`() {
        val started = placed().startReturn(returnId, mapOf(lamp.productId to 1), at).unwrap() as ReturnStarted

        assertFailsWith<IllegalStateException> { placed().applyEvent(started.copy(sequenceNumber = 2)) }
    }

    @Test
    fun `a return started twice or returning more than can come back is a bug`() {
        val order = returning()

        assertFailsWith<IllegalStateException> {
            order.applyEvent(ReturnStarted(id, sequenceNumber = 2, createdAt = at, returnId, lines = emptyList()))
        }
        assertFailsWith<IllegalStateException> {
            order.applyEvent(
                ReturnStarted(
                    id,
                    sequenceNumber = 2,
                    createdAt = at,
                    ReturnId.random(),
                    lines = listOf(ReturnLine(lamp.productId, quantity = 2, unitPrice = lamp.unitPrice))
                )
            )
        }
    }

    @Test
    fun `a step for a return the order does not have is a bug`() {
        assertFailsWith<IllegalStateException> {
            placed().applyEvent(ReturnRefundFailed(id, sequenceNumber = 1, createdAt = at, returnId))
        }
    }

    @Test
    fun `a step moves only its own return`() {
        val otherId = ReturnId.random()
        val both = returning().let { order ->
            order.applyEvent(order.startReturn(otherId, mapOf(desk.productId to 1), at).unwrap())
        }
        val restocked = both.applyEvent(both.recordRestocked(returnId, at).unwrap())

        assertEquals(ReturnStatus.Restocked, restocked.findReturn(returnId)?.status)
        assertEquals(ReturnStatus.Started, restocked.findReturn(otherId)?.status)
    }

    @Test
    fun `a return and its refund are worth what their lines cost together`() {
        // A lamp at $10.00 and the desk at $250.00
        val started = placed().let { order -> order.applyEvent(order.startReturn(returnId, mapOf(lamp.productId to 1, desk.productId to 1), at).unwrap()) }
        val restocked = started.applyEvent(started.recordRestocked(returnId, at).unwrap())
        val refunded = restocked.recordRefunded(returnId, "re_1", at).unwrap() as ReturnRefunded

        assertEquals(Money.usd(26000).unwrap(), started.findReturn(returnId)?.amount)
        assertEquals(Money.usd(26000).unwrap(), refunded.amount)
    }

    @Test
    fun `a return line must return at least one`() {
        assertFailsWith<IllegalArgumentException> { ReturnLine(lamp.productId, quantity = 0, unitPrice = lamp.unitPrice) }
    }
}
