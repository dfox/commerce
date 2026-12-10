package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.DomainError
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
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.ActiveReservationExists
import io.dfox.commerce.domain.inventory.InsufficientStock
import io.dfox.commerce.domain.inventory.InvalidStockQuantity
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.ReservationAlreadyExists
import io.dfox.commerce.domain.inventory.ReservationBeingBought
import io.dfox.commerce.domain.inventory.ReservationClosed
import io.dfox.commerce.domain.inventory.ReservationNotFound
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
import io.dfox.commerce.domain.payments.Refund
import io.dfox.commerce.domain.payments.RefundAlreadyRecorded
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
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.remote.ActiveReservationExists as AvroActiveReservationExists
import io.dfox.commerce.avro.remote.AttributeAlreadyExists as AvroAttributeAlreadyExists
import io.dfox.commerce.avro.remote.AttributeNotFound as AvroAttributeNotFound
import io.dfox.commerce.avro.remote.AttributeVersionConflict as AvroAttributeVersionConflict
import io.dfox.commerce.avro.remote.Authorize as AvroAuthorize
import io.dfox.commerce.avro.remote.AuthorizationAnswer as AvroAuthorizationAnswer
import io.dfox.commerce.avro.remote.Capture as AvroCapture
import io.dfox.commerce.avro.remote.CaptureAnswer as AvroCaptureAnswer
import io.dfox.commerce.avro.remote.CartAlreadyExists as AvroCartAlreadyExists
import io.dfox.commerce.avro.remote.CartNotFound as AvroCartNotFound
import io.dfox.commerce.avro.remote.CartVersionConflict as AvroCartVersionConflict
import io.dfox.commerce.avro.remote.CheckoutAlreadyExists as AvroCheckoutAlreadyExists
import io.dfox.commerce.avro.remote.CheckoutNotFound as AvroCheckoutNotFound
import io.dfox.commerce.avro.remote.CheckoutVersionConflict as AvroCheckoutVersionConflict
import io.dfox.commerce.avro.remote.CommitStock as AvroCommitStock
import io.dfox.commerce.avro.remote.DeadLetterAlreadyExists as AvroDeadLetterAlreadyExists
import io.dfox.commerce.avro.remote.DeadLetterNotFound as AvroDeadLetterNotFound
import io.dfox.commerce.avro.remote.DeadLetterVersionConflict as AvroDeadLetterVersionConflict
import io.dfox.commerce.avro.remote.Done as AvroDone
import io.dfox.commerce.avro.remote.DuplicateSku as AvroDuplicateSku
import io.dfox.commerce.avro.remote.HoldStock as AvroHoldStock
import io.dfox.commerce.avro.remote.InsufficientStock as AvroInsufficientStock
import io.dfox.commerce.avro.remote.InvalidStockQuantity as AvroInvalidStockQuantity
import io.dfox.commerce.avro.remote.OrderAlreadyExists as AvroOrderAlreadyExists
import io.dfox.commerce.avro.remote.OrderNotFound as AvroOrderNotFound
import io.dfox.commerce.avro.remote.OrderVersionConflict as AvroOrderVersionConflict
import io.dfox.commerce.avro.remote.PaymentAnswer as AvroPaymentAnswer
import io.dfox.commerce.avro.remote.PaymentCall as AvroPaymentCall
import io.dfox.commerce.avro.remote.PaymentRefusal as AvroPaymentRefusal
import io.dfox.commerce.avro.remote.PinStock as AvroPinStock
import io.dfox.commerce.avro.remote.ProductAlreadyExists as AvroProductAlreadyExists
import io.dfox.commerce.avro.remote.ProductNotFound as AvroProductNotFound
import io.dfox.commerce.avro.remote.ProductVersionConflict as AvroProductVersionConflict
import io.dfox.commerce.avro.remote.ReceiveFirstStock as AvroReceiveFirstStock
import io.dfox.commerce.avro.remote.ReceiveStock as AvroReceiveStock
import io.dfox.commerce.avro.remote.Refund as AvroRefund
import io.dfox.commerce.avro.remote.RefundAlreadyRecorded as AvroRefundAlreadyRecorded
import io.dfox.commerce.avro.remote.RefundAnswer as AvroRefundAnswer
import io.dfox.commerce.avro.remote.Refusal as AvroRefusal
import io.dfox.commerce.avro.remote.ReleaseStock as AvroReleaseStock
import io.dfox.commerce.avro.remote.RemoveStock as AvroRemoveStock
import io.dfox.commerce.avro.remote.ReservationAlreadyExists as AvroReservationAlreadyExists
import io.dfox.commerce.avro.remote.ReservationBeingBought as AvroReservationBeingBought
import io.dfox.commerce.avro.remote.ReservationClosed as AvroReservationClosed
import io.dfox.commerce.avro.remote.ReservationNotFound as AvroReservationNotFound
import io.dfox.commerce.avro.remote.ReservationVersionConflict as AvroReservationVersionConflict
import io.dfox.commerce.avro.remote.ReturnStock as AvroReturnStock
import io.dfox.commerce.avro.remote.StockAlreadyReturned as AvroStockAlreadyReturned
import io.dfox.commerce.avro.remote.StockChangeRequest as AvroStockChangeRequest
import io.dfox.commerce.avro.remote.StockLimitExceeded as AvroStockLimitExceeded
import io.dfox.commerce.avro.remote.StockShortage as AvroStockShortage
import io.dfox.commerce.avro.remote.UnpinStock as AvroUnpinStock
import io.dfox.commerce.avro.remote.Void as AvroVoid
import io.dfox.commerce.avro.reservations.ReleaseReason as AvroReleaseReason
import io.dfox.commerce.avro.stored.Reservation as AvroStoredReservation
import io.dfox.commerce.avro.stored.ReservationStatus as AvroReservationStatus

/**
 * What one node sends the node that owns an entity, and what comes back, written as Avro: why a
 * save or a stock change was refused, a stock change, and a call to the payment processor and its
 * answer. A saved event goes as its own record, which its family's mapping writes. Each kind of
 * refusal is matched exhaustively, so a new one doesn't build until it can be sent.
 */
object RemoteAvro {

    /**
     * Writes why a save or a stock change was refused.
     *
     * @param error the refusal
     * @return the refusal as bytes that carry their type
     * @throws IllegalArgumentException if it isn't one that a save or a stock change returns, which
     * indicates a bug
     */
    fun encodeRefusal(error: DomainError): ByteArray = AvroCodec.encodeValue(AvroRefusal(refusalOf(error)))

    /**
     * Reads a refusal that [encodeRefusal] wrote.
     *
     * @param bytes the refusal as bytes
     * @return the refusal, or why it can't be read
     */
    fun decodeRefusal(bytes: ByteArray): Result<DomainError, EventDecodeFailed> =
        AvroCodec.decodeValue(bytes).andThen { record ->
            if (record is AvroRefusal) toDomainError(record.error) else unknown(record)
        }

    /**
     * Writes a change to a product's stock, for the node that owns the product.
     *
     * @param productId the product
     * @param change the change
     * @return the change as bytes that carry their type
     */
    fun encodeStockChange(productId: ProductId, change: StockChange): ByteArray =
        AvroCodec.encodeValue(AvroStockChangeRequest(productId.value.toAvro(), change.toAvro()))

    /**
     * Reads a change that [encodeStockChange] wrote.
     *
     * @param bytes the change as bytes
     * @return the product and the change to its stock, or why they can't be read
     */
    fun decodeStockChange(bytes: ByteArray): Result<Pair<ProductId, StockChange>, EventDecodeFailed> =
        AvroCodec.decodeValue(bytes).andThen { record ->
            if (record is AvroStockChangeRequest) {
                toStockChange(record.change).map { change -> ProductId(record.productId.toUuid()) to change }
            }
            else {
                unknown(record)
            }
        }

    /**
     * Writes a call to the payment processor, for the node that owns what it's about.
     *
     * @param call the call
     * @return the call as bytes that carry their type
     */
    fun encodeCall(call: ProcessorCall): ByteArray = AvroCodec.encodeValue(AvroPaymentCall(call.toAvro()))

    /**
     * Reads a call that [encodeCall] wrote.
     *
     * @param bytes the call as bytes
     * @return the call, or why it can't be read
     */
    fun decodeCall(bytes: ByteArray): Result<ProcessorCall, EventDecodeFailed> =
        AvroCodec.decodeValue(bytes).andThen { record ->
            if (record is AvroPaymentCall) toProcessorCall(record.call) else unknown(record)
        }

    /**
     * Writes the payment processor's answer to a call, for the node that sent it.
     *
     * @param answer the answer
     * @return the answer as bytes that carry their type
     */
    fun encodeAnswer(answer: ProcessorAnswer): ByteArray = AvroCodec.encodeValue(AvroPaymentAnswer(answer.toAvro()))

    /**
     * Reads an answer that [encodeAnswer] wrote.
     *
     * @param bytes the answer as bytes
     * @return the answer, or why it can't be read
     */
    fun decodeAnswer(bytes: ByteArray): Result<ProcessorAnswer, EventDecodeFailed> =
        AvroCodec.decodeValue(bytes).andThen { record ->
            if (record is AvroPaymentAnswer) toProcessorAnswer(record.answer) else unknown(record)
        }

    private fun refusalOf(error: DomainError): SpecificRecord =
        when (error) {
            is CartRepositoryError -> error.toAvro()
            is OrderRepositoryError -> error.toAvro()
            is CheckoutRepositoryError -> error.toAvro()
            is ProductRepositoryError -> error.toAvro()
            is AttributeRepositoryError -> error.toAvro()
            is DeadLetterRepositoryError -> error.toAvro()
            is RefundRepositoryError -> error.toAvro()
            is InventoryError -> error.toAvro()
            else -> throw IllegalArgumentException("${error::class.simpleName} isn't sent between nodes")
        }

    private fun CartRepositoryError.toAvro(): SpecificRecord =
        when (this) {
            is CartAlreadyExists -> AvroCartAlreadyExists(cartId.value.toAvro())
            is CartNotFound -> AvroCartNotFound(cartId.value.toAvro())
            is CartVersionConflict -> AvroCartVersionConflict(cartId.value.toAvro(), currentVersion, sequenceNumber)
        }

    private fun OrderRepositoryError.toAvro(): SpecificRecord =
        when (this) {
            is OrderAlreadyExists -> AvroOrderAlreadyExists(orderId.value.toAvro())
            is OrderNotFound -> AvroOrderNotFound(orderId.value.toAvro())
            is OrderVersionConflict -> AvroOrderVersionConflict(orderId.value.toAvro(), sequenceNumber - 1, currentVersion)
        }

    private fun CheckoutRepositoryError.toAvro(): SpecificRecord =
        when (this) {
            is CheckoutAlreadyExists -> AvroCheckoutAlreadyExists(checkoutId.value.toAvro())
            is CheckoutNotFound -> AvroCheckoutNotFound(checkoutId.value.toAvro())
            is CheckoutVersionConflict -> AvroCheckoutVersionConflict(checkoutId.value.toAvro(), sequenceNumber - 1, currentVersion)
        }

    private fun ProductRepositoryError.toAvro(): SpecificRecord =
        when (this) {
            is ProductAlreadyExists -> AvroProductAlreadyExists(productId.value.toAvro())
            is ProductNotFound -> AvroProductNotFound(productId.value.toAvro())
            is DuplicateSku -> AvroDuplicateSku(sku.value)
            is ProductVersionConflict -> AvroProductVersionConflict(productId.value.toAvro(), currentVersion, sequenceNumber)
        }

    private fun AttributeRepositoryError.toAvro(): SpecificRecord =
        when (this) {
            is AttributeAlreadyExists -> AvroAttributeAlreadyExists(attributeId.value.toAvro())
            is AttributeNotFound -> AvroAttributeNotFound(attributeId.value.toAvro())
            is AttributeVersionConflict -> AvroAttributeVersionConflict(attributeId.value.toAvro(), currentVersion, sequenceNumber)
        }

    private fun DeadLetterRepositoryError.toAvro(): SpecificRecord =
        when (this) {
            is DeadLetterAlreadyExists -> AvroDeadLetterAlreadyExists(deadLetterId.value.toAvro())
            is DeadLetterNotFound -> AvroDeadLetterNotFound(deadLetterId.value.toAvro())
            is DeadLetterVersionConflict -> AvroDeadLetterVersionConflict(deadLetterId.value.toAvro(), currentVersion, sequenceNumber)
        }

    private fun RefundRepositoryError.toAvro(): SpecificRecord =
        when (this) {
            is RefundAlreadyRecorded -> AvroRefundAlreadyRecorded(reference)
        }

    private fun InventoryError.toAvro(): SpecificRecord =
        when (this) {
            is InvalidStockQuantity -> AvroInvalidStockQuantity(quantity)
            is StockLimitExceeded -> AvroStockLimitExceeded(productId.value.toAvro(), onHand, received)
            is InsufficientStock -> AvroInsufficientStock(
                shortages.map { AvroStockShortage(it.productId.value.toAvro(), it.requested, it.available) }
            )
            is StockAlreadyReturned -> AvroStockAlreadyReturned(restockId.value.toAvro())
            is ReservationNotFound -> AvroReservationNotFound(reservationId.value.toAvro())
            is ReservationClosed -> AvroReservationClosed(
                status.toAvro(),
                (status as? ReservationStatus.Released)?.reason?.toAvro()
            )
            is ReservationBeingBought -> AvroReservationBeingBought(reservationId.value.toAvro())
            is ActiveReservationExists -> AvroActiveReservationExists(StoredReservationAvro.toAvro(existing) as AvroStoredReservation)
            is ReservationAlreadyExists -> AvroReservationAlreadyExists(reservationId.value.toAvro())
            is ReservationVersionConflict -> AvroReservationVersionConflict(reservationId.value.toAvro(), sequenceNumber - 1, currentVersion)
        }

    /** The refusal is a union in the schema, so it's read back as whichever record it holds */
    private fun toDomainError(record: Any): Result<DomainError, EventDecodeFailed> =
        when (record) {
            is AvroCartAlreadyExists -> Ok(CartAlreadyExists(CartId(record.cartId.toUuid())))
            is AvroCartNotFound -> Ok(CartNotFound(CartId(record.cartId.toUuid())))
            is AvroCartVersionConflict ->
                Ok(CartVersionConflict(CartId(record.cartId.toUuid()), record.currentVersion, record.sequenceNumber))
            is AvroOrderAlreadyExists -> Ok(OrderAlreadyExists(OrderId(record.orderId.toUuid())))
            is AvroOrderNotFound -> Ok(OrderNotFound(OrderId(record.orderId.toUuid())))
            is AvroOrderVersionConflict -> Ok(OrderVersionConflict(OrderId(record.orderId.toUuid()), record.actual, record.expected + 1))
            is AvroCheckoutAlreadyExists -> Ok(CheckoutAlreadyExists(CheckoutId(record.checkoutId.toUuid())))
            is AvroCheckoutNotFound -> Ok(CheckoutNotFound(CheckoutId(record.checkoutId.toUuid())))
            is AvroCheckoutVersionConflict ->
                Ok(CheckoutVersionConflict(CheckoutId(record.checkoutId.toUuid()), record.actual, record.expected + 1))
            is AvroProductAlreadyExists -> Ok(ProductAlreadyExists(ProductId(record.productId.toUuid())))
            is AvroProductNotFound -> Ok(ProductNotFound(ProductId(record.productId.toUuid())))
            is AvroDuplicateSku -> record.sku.toSku().map(::DuplicateSku)
            is AvroProductVersionConflict ->
                Ok(ProductVersionConflict(ProductId(record.productId.toUuid()), record.currentVersion, record.sequenceNumber))
            is AvroAttributeAlreadyExists -> Ok(AttributeAlreadyExists(AttributeId(record.attributeId.toUuid())))
            is AvroAttributeNotFound -> Ok(AttributeNotFound(AttributeId(record.attributeId.toUuid())))
            is AvroAttributeVersionConflict ->
                Ok(AttributeVersionConflict(AttributeId(record.attributeId.toUuid()), record.currentVersion, record.sequenceNumber))
            is AvroDeadLetterAlreadyExists -> Ok(DeadLetterAlreadyExists(DeadLetterId(record.deadLetterId.toUuid())))
            is AvroDeadLetterNotFound -> Ok(DeadLetterNotFound(DeadLetterId(record.deadLetterId.toUuid())))
            is AvroDeadLetterVersionConflict ->
                Ok(DeadLetterVersionConflict(DeadLetterId(record.deadLetterId.toUuid()), record.currentVersion, record.sequenceNumber))
            is AvroRefundAlreadyRecorded -> Ok(RefundAlreadyRecorded(record.reference))
            is AvroInvalidStockQuantity -> Ok(InvalidStockQuantity(record.quantity))
            is AvroStockLimitExceeded -> Ok(StockLimitExceeded(ProductId(record.productId.toUuid()), record.onHand, record.received))
            is AvroInsufficientStock -> Ok(
                InsufficientStock(record.shortages.map { StockShortage(ProductId(it.productId.toUuid()), it.requested, it.available) })
            )
            is AvroStockAlreadyReturned -> Ok(StockAlreadyReturned(RestockId(record.restockId.toUuid())))
            is AvroReservationNotFound -> Ok(ReservationNotFound(ReservationId(record.reservationId.toUuid())))
            is AvroReservationClosed -> record.status.toReservationStatus(record.releaseReason).map(::ReservationClosed)
            is AvroReservationBeingBought -> Ok(ReservationBeingBought(ReservationId(record.reservationId.toUuid())))
            is AvroActiveReservationExists -> StoredReservationAvro.fromAvro(record.existing).map(::ActiveReservationExists)
            is AvroReservationAlreadyExists -> Ok(ReservationAlreadyExists(ReservationId(record.reservationId.toUuid())))
            is AvroReservationVersionConflict ->
                Ok(ReservationVersionConflict(ReservationId(record.reservationId.toUuid()), record.actual, record.expected + 1))
            else -> unknown(record)
        }

    private fun StockChange.toAvro(): SpecificRecord =
        when (this) {
            is StockChange.Receive -> AvroReceiveStock(quantity, at.toAvro())
            is StockChange.ReceiveFirst -> AvroReceiveFirstStock(quantity, at.toAvro())
            is StockChange.Remove -> AvroRemoveStock(quantity, at.toAvro())
            is StockChange.Return -> AvroReturnStock(quantity, restockId.value.toAvro(), at.toAvro())
            is StockChange.Hold -> AvroHoldStock(reservationId.value.toAvro(), quantity, expiresAt.toAvro(), at.toAvro())
            is StockChange.Pin -> AvroPinStock(reservationId.value.toAvro(), at.toAvro())
            is StockChange.Unpin -> AvroUnpinStock(reservationId.value.toAvro(), at.toAvro())
            is StockChange.Commit -> AvroCommitStock(reservationId.value.toAvro(), at.toAvro())
            is StockChange.Release -> AvroReleaseStock(reservationId.value.toAvro(), reason.toAvro(), at.toAvro())
        }

    private fun toStockChange(record: Any): Result<StockChange, EventDecodeFailed> =
        when (record) {
            is AvroReceiveStock -> Ok(StockChange.Receive(record.quantity, record.at.toInstant()))
            is AvroReceiveFirstStock -> Ok(StockChange.ReceiveFirst(record.quantity, record.at.toInstant()))
            is AvroRemoveStock -> Ok(StockChange.Remove(record.quantity, record.at.toInstant()))
            is AvroReturnStock -> Ok(StockChange.Return(record.quantity, RestockId(record.restockId.toUuid()), record.at.toInstant()))
            is AvroHoldStock -> Ok(
                StockChange.Hold(
                    ReservationId(record.reservationId.toUuid()),
                    record.quantity,
                    expiresAt = record.expiresAt.toInstant(),
                    at = record.at.toInstant()
                )
            )
            is AvroPinStock -> Ok(StockChange.Pin(ReservationId(record.reservationId.toUuid()), record.at.toInstant()))
            is AvroUnpinStock -> Ok(StockChange.Unpin(ReservationId(record.reservationId.toUuid()), record.at.toInstant()))
            is AvroCommitStock -> Ok(StockChange.Commit(ReservationId(record.reservationId.toUuid()), record.at.toInstant()))
            is AvroReleaseStock -> Ok(
                StockChange.Release(ReservationId(record.reservationId.toUuid()), record.reason.toReleaseReason(), record.at.toInstant())
            )
            else -> unknown(record)
        }

    private fun ProcessorCall.toAvro(): SpecificRecord =
        when (this) {
            is ProcessorCall.Authorize -> AvroAuthorize(amount.toAvro(), method.token, reference, idempotencyKey)
            is ProcessorCall.Capture -> AvroCapture(authorizationId, idempotencyKey)
            is ProcessorCall.Void -> AvroVoid(authorizationId, idempotencyKey)
            is ProcessorCall.Refund -> AvroRefund(captureId, amount.toAvro(), reference, idempotencyKey)
        }

    private fun toProcessorCall(record: Any): Result<ProcessorCall, EventDecodeFailed> =
        when (record) {
            is AvroAuthorize -> record.amount.toMoney().map { amount ->
                ProcessorCall.Authorize(
                    amount,
                    method = PaymentMethod(record.method),
                    reference = record.reference,
                    idempotencyKey = record.idempotencyKey
                )
            }
            is AvroCapture -> Ok(ProcessorCall.Capture(record.authorizationId, record.idempotencyKey))
            is AvroVoid -> Ok(ProcessorCall.Void(record.authorizationId, record.idempotencyKey))
            is AvroRefund -> record.amount.toMoney().map { amount ->
                ProcessorCall.Refund(
                    captureId = record.captureId,
                    amount,
                    reference = record.reference,
                    idempotencyKey = record.idempotencyKey
                )
            }
            else -> unknown(record)
        }

    private fun ProcessorAnswer.toAvro(): SpecificRecord =
        when (this) {
            is ProcessorAnswer.Authorized -> authorization.toAvro()
            is ProcessorAnswer.Captured -> capture.toAvro()
            is ProcessorAnswer.Refunded -> AvroRefundAnswer(refund.id, refund.captureId, refund.amount.toAvro())
            ProcessorAnswer.Done -> AvroDone()
            is ProcessorAnswer.Refused -> AvroPaymentRefusal(with(PaymentWebhookAvro) { error.toAvro() })
        }

    private fun toProcessorAnswer(record: Any): Result<ProcessorAnswer, EventDecodeFailed> =
        when (record) {
            is AvroAuthorizationAnswer -> record.toAuthorization().map(ProcessorAnswer::Authorized)
            is AvroCaptureAnswer -> record.toCapture().map(ProcessorAnswer::Captured)
            is AvroRefundAnswer -> record.amount.toMoney().map { amount ->
                ProcessorAnswer.Refunded(Refund(record.id, record.captureId, amount))
            }
            is AvroDone -> Ok(ProcessorAnswer.Done)
            is AvroPaymentRefusal -> with(PaymentWebhookAvro) { record.error.toPaymentError() }.map(ProcessorAnswer::Refused)
            else -> unknown(record)
        }

    private fun Authorization.toAvro() = AvroAuthorizationAnswer(id, amount.toAvro(), reference)

    private fun AvroAuthorizationAnswer.toAuthorization(): Result<Authorization, EventDecodeFailed> =
        amount.toMoney().map { amount -> Authorization(id, amount, reference) }

    private fun Capture.toAvro() = AvroCaptureAnswer(id, authorizationId, amount.toAvro())

    private fun AvroCaptureAnswer.toCapture(): Result<Capture, EventDecodeFailed> =
        amount.toMoney().map { amount -> Capture(id, authorizationId, amount) }

    private fun ReservationStatus.toAvro(): AvroReservationStatus =
        when (this) {
            ReservationStatus.Holding -> AvroReservationStatus.HOLDING
            ReservationStatus.Active -> AvroReservationStatus.ACTIVE
            ReservationStatus.Pinned -> AvroReservationStatus.PINNED
            ReservationStatus.Committed -> AvroReservationStatus.COMMITTED
            is ReservationStatus.Released -> AvroReservationStatus.RELEASED
        }

    /** The status, or an [EventDecodeFailed] for a released one sent without its reason */
    private fun AvroReservationStatus.toReservationStatus(reason: AvroReleaseReason?): Result<ReservationStatus, EventDecodeFailed> =
        when (this) {
            AvroReservationStatus.HOLDING -> Ok(ReservationStatus.Holding)
            AvroReservationStatus.ACTIVE -> Ok(ReservationStatus.Active)
            AvroReservationStatus.PINNED -> Ok(ReservationStatus.Pinned)
            AvroReservationStatus.COMMITTED -> Ok(ReservationStatus.Committed)
            AvroReservationStatus.RELEASED ->
                reason?.let { Ok(ReservationStatus.Released(it.toReleaseReason())) }
                    ?: Err(EventDecodeFailed("A released reservation was sent without its reason"))
        }

    private fun ReleaseReason.toAvro(): AvroReleaseReason =
        when (this) {
            ReleaseReason.REQUESTED -> AvroReleaseReason.REQUESTED
            ReleaseReason.EXPIRED -> AvroReleaseReason.EXPIRED
        }

    private fun AvroReleaseReason.toReleaseReason(): ReleaseReason =
        when (this) {
            AvroReleaseReason.REQUESTED -> ReleaseReason.REQUESTED
            AvroReleaseReason.EXPIRED -> ReleaseReason.EXPIRED
        }
}
