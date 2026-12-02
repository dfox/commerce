package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.attribute.AttributeAlreadyExists
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeNotFound
import io.dfox.commerce.domain.catalog.attribute.AttributeRepositoryError
import io.dfox.commerce.domain.catalog.attribute.AttributeVersionConflict
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.dfox.commerce.domain.catalog.product.ProductAlreadyExists
import io.dfox.commerce.domain.catalog.product.ProductNotFound
import io.dfox.commerce.domain.catalog.product.ProductRepositoryError
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.ActiveReservationExists
import io.dfox.commerce.domain.inventory.InsufficientStock
import io.dfox.commerce.domain.inventory.InvalidStockQuantity
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationAlreadyExists
import io.dfox.commerce.domain.inventory.ReservationBeingBought
import io.dfox.commerce.domain.inventory.ReservationClosed
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationNotFound
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.inventory.ReservationVersionConflict
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.inventory.StockChange
import io.dfox.commerce.domain.inventory.StockLimitExceeded
import io.dfox.commerce.domain.inventory.StockShortage
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterAlreadyExists
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterNotFound
import io.dfox.commerce.domain.operations.deadletter.DeadLetterRepositoryError
import io.dfox.commerce.domain.operations.deadletter.DeadLetterVersionConflict
import io.dfox.commerce.domain.payments.Authorization
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.Refund
import io.dfox.commerce.domain.payments.RefundAlreadyRecorded
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRepositoryError
import io.dfox.commerce.domain.sales.cart.CartAlreadyExists
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartNotFound
import io.dfox.commerce.domain.sales.cart.CartRepositoryError
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.domain.sales.checkout.CheckoutAlreadyExists
import io.dfox.commerce.domain.sales.checkout.CheckoutNotFound
import io.dfox.commerce.domain.sales.checkout.CheckoutRepositoryError
import io.dfox.commerce.domain.sales.checkout.CheckoutVersionConflict
import io.dfox.commerce.domain.sales.order.OrderAlreadyExists
import io.dfox.commerce.domain.sales.order.OrderNotFound
import io.dfox.commerce.domain.sales.order.OrderRepositoryError
import io.dfox.commerce.domain.sales.order.OrderVersionConflict
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
import kotlin.reflect.KClass
import kotlin.test.Test
import io.dfox.commerce.avro.remote.Refusal as AvroRefusal
import io.dfox.commerce.avro.remote.ReservationClosed as AvroReservationClosed
import io.dfox.commerce.avro.stored.ReservationStatus as AvroReservationStatus
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import com.github.michaelbull.result.getError
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

class RemoteAvroTest {

    // Nanoseconds, which a time must keep to be read back equal
    private val at = Instant.parse("2026-01-01T12:00:00.123456789Z")
    private val productId = ProductId.random()
    private val reservationId = ReservationId.random()
    private val restockId = RestockId.random()
    private val twenty = Money.usd(2000).unwrap()

    // Holding, at version 0, for 2 of productId
    private val reservation = Reservation.applyRequested(
        Reservation.request(ReservationRequest(reservationId, "cart-1", listOf(ReservationLine(productId, 2)), at), at)
    )

    /** Every class that's a case of [family], through any families inside it */
    private fun cases(family: KClass<*>): Set<KClass<*>> =
        family.sealedSubclasses.flatMap { if (it.isSealed) cases(it) else listOf(it) }.toSet()

    /** Every one of [errors] is read back as it was sent, and there's one of each case of [family] */
    private fun assertSendsEvery(family: KClass<*>, errors: List<DomainError>) {
        errors.forEach { error -> assertEquals(error, RemoteAvro.decodeRefusal(RemoteAvro.encodeRefusal(error)).unwrap()) }
        assertEquals(cases(family), errors.map { it::class }.toSet())
    }

    @Test
    fun `sends every refusal of a save`() {
        assertSendsEvery(
            CartRepositoryError::class,
            CartId.random().let { id -> listOf(CartAlreadyExists(id), CartNotFound(id), CartVersionConflict(id, 3, 5)) }
        )
        assertSendsEvery(
            OrderRepositoryError::class,
            OrderId.random().let { id -> listOf(OrderAlreadyExists(id), OrderNotFound(id), OrderVersionConflict(id, 1, 2)) }
        )
        assertSendsEvery(
            CheckoutRepositoryError::class,
            CheckoutId.random().let { id -> listOf(CheckoutAlreadyExists(id), CheckoutNotFound(id), CheckoutVersionConflict(id, 1, 2)) }
        )
        assertSendsEvery(
            ProductRepositoryError::class,
            listOf(ProductAlreadyExists(productId), ProductNotFound(productId), DuplicateSku(sku("KIT-1")), ProductVersionConflict(productId, 2, 4))
        )
        assertSendsEvery(
            AttributeRepositoryError::class,
            AttributeId.random().let { id -> listOf(AttributeAlreadyExists(id), AttributeNotFound(id), AttributeVersionConflict(id, 1, 3)) }
        )
        assertSendsEvery(
            DeadLetterRepositoryError::class,
            DeadLetterId.random().let { id -> listOf(DeadLetterAlreadyExists(id), DeadLetterNotFound(id), DeadLetterVersionConflict(id, 1, 3)) }
        )
        assertSendsEvery(RefundRepositoryError::class, listOf(RefundAlreadyRecorded("ret_1")))
    }

    @Test
    fun `sends every refusal of a stock change and each reservation status`() {
        val closed = listOf(
            ReservationStatus.Holding,
            ReservationStatus.Active,
            ReservationStatus.Pinned,
            ReservationStatus.Committed
        ) + ReleaseReason.entries.map(ReservationStatus::Released)

        assertSendsEvery(
            InventoryError::class,
            listOf(
                InvalidStockQuantity(0),
                StockLimitExceeded(productId, onHand = 5, received = 1_000_000),
                InsufficientStock(listOf(StockShortage(productId, requested = 3, available = 1))),
                StockAlreadyReturned(restockId),
                ReservationNotFound(reservationId),
                ReservationBeingBought(reservationId),
                ActiveReservationExists(reservation),
                ReservationAlreadyExists(reservationId),
                ReservationVersionConflict(reservationId, 1, 2)
            ) + closed.map(::ReservationClosed)
        )
    }

    @Test
    fun `sends every stock change`() {
        val changes = listOf(
            StockChange.Receive(5, at),
            StockChange.ReceiveFirst(5, at),
            StockChange.Remove(2, at),
            StockChange.Return(1, restockId, at),
            StockChange.Hold(reservationId, 2, expiresAt = at, at = at),
            StockChange.Pin(reservationId, at),
            StockChange.Unpin(reservationId, at),
            StockChange.Commit(reservationId, at),
            StockChange.Release(reservationId, ReleaseReason.EXPIRED, at)
        )

        changes.forEach { change ->
            assertEquals(productId to change, RemoteAvro.decodeStockChange(RemoteAvro.encodeStockChange(productId, change)).unwrap())
        }
        assertEquals(StockChange::class.sealedSubclasses.toSet(), changes.map { it::class }.toSet())
    }

    @Test
    fun `sends every call to the processor and every answer`() {
        val calls = listOf(
            ProcessorCall.Authorize(twenty, PaymentMethod("pm_card_visa"), reference = "ref_1", idempotencyKey = "key_1"),
            ProcessorCall.Capture("auth_1", "key_2"),
            ProcessorCall.Void("auth_1", "key_3"),
            ProcessorCall.Refund("cap_1", twenty, reference = "ret_1", idempotencyKey = "key_4")
        )
        val capture = Capture("cap_1", "auth_1", twenty)
        val answers = listOf(
            ProcessorAnswer.Authorized(Authorization("auth_1", twenty, "ref_1")),
            ProcessorAnswer.Captured(capture),
            ProcessorAnswer.Refunded(Refund("re_1", "cap_1", twenty)),
            ProcessorAnswer.Done,
            ProcessorAnswer.Refused(PaymentUnavailable),
            ProcessorAnswer.Refused(RefundExceedsCapture("cap_1", refundable = twenty, requested = Money.usd(2500).unwrap()))
        )

        calls.forEach { call -> assertEquals(call, RemoteAvro.decodeCall(RemoteAvro.encodeCall(call)).unwrap()) }
        answers.forEach { answer -> assertEquals(answer, RemoteAvro.decodeAnswer(RemoteAvro.encodeAnswer(answer)).unwrap()) }
        assertEquals(ProcessorCall::class.sealedSubclasses.toSet(), calls.map { it::class }.toSet())
        assertEquals(ProcessorAnswer::class.sealedSubclasses.toSet(), answers.map { it::class }.toSet())
    }

    @Test
    fun `an error that no save returns is a bug`() {
        val _ = assertFailsWith<IllegalArgumentException> { RemoteAvro.encodeRefusal(PaymentUnavailable) }
    }

    @Test
    fun `a message of another kind can't be read`() {
        val change = RemoteAvro.encodeStockChange(productId, StockChange.Receive(1, at))
        val refusal = RemoteAvro.encodeRefusal(CartNotFound(CartId.random()))
        val reason = "Unknown event io.dfox.commerce.avro.remote.StockChangeRequest"

        assertEquals(EventDecodeFailed(reason), RemoteAvro.decodeRefusal(change).getError())
        assertEquals(EventDecodeFailed("Unknown event io.dfox.commerce.avro.remote.Refusal"), RemoteAvro.decodeStockChange(refusal).getError())
        assertEquals(EventDecodeFailed(reason), RemoteAvro.decodeCall(change).getError())
        assertEquals(EventDecodeFailed(reason), RemoteAvro.decodeAnswer(change).getError())
    }

    @Test
    fun `a released reservation sent without its reason is a bug`() {
        val bytes = AvroCodec.encodeValue(AvroRefusal(AvroReservationClosed(AvroReservationStatus.RELEASED, null)))

        val error = assertFailsWith<IllegalStateException> { RemoteAvro.decodeRefusal(bytes) }

        assertEquals("A released reservation was sent without its reason", error.message)
    }
}
