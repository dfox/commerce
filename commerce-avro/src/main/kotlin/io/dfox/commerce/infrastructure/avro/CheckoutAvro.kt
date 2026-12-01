package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.combine
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.CheckoutCompleted
import io.dfox.commerce.domain.sales.checkout.CheckoutCompletionAbandoned
import io.dfox.commerce.domain.sales.checkout.CheckoutCompletionBegan
import io.dfox.commerce.domain.sales.checkout.CheckoutEnded
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutStarted
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.checkouts.CheckoutCompleted as AvroCheckoutCompleted
import io.dfox.commerce.avro.checkouts.CheckoutCompletionAbandoned as AvroCheckoutCompletionAbandoned
import io.dfox.commerce.avro.checkouts.CheckoutCompletionBegan as AvroCheckoutCompletionBegan
import io.dfox.commerce.avro.checkouts.CheckoutEnded as AvroCheckoutEnded
import io.dfox.commerce.avro.checkouts.CheckoutLine as AvroCheckoutLine
import io.dfox.commerce.avro.checkouts.CheckoutStarted as AvroCheckoutStarted
import io.dfox.commerce.avro.checkouts.EndReason as AvroEndReason

/** The mapping for a checkout's events */
object CheckoutAvro : AvroMapping<CheckoutEvent> {

    override fun toAvro(event: CheckoutEvent): SpecificRecord =
        when (event) {
            is CheckoutStarted -> AvroCheckoutStarted.newBuilder()
                .setCheckoutId(event.checkoutId.value.toAvro())
                .setCreatedAt(event.createdAt.toAvro())
                .setCartId(event.cartId.value.toAvro())
                .setCartVersion(event.cartVersion)
                .setReservationId(event.reservationId.value.toAvro())
                .setLines(event.lines.map { it.toAvro() })
                .setExpiresAt(event.expiresAt.toAvro())
                .build()
            is CheckoutCompletionBegan -> AvroCheckoutCompletionBegan.newBuilder()
                .setCheckoutId(event.checkoutId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .build()
            is CheckoutCompletionAbandoned -> AvroCheckoutCompletionAbandoned.newBuilder()
                .setCheckoutId(event.checkoutId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .build()
            is CheckoutCompleted -> AvroCheckoutCompleted.newBuilder()
                .setCheckoutId(event.checkoutId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReservationId(event.reservationId.value.toAvro())
                .build()
            is CheckoutEnded -> AvroCheckoutEnded.newBuilder()
                .setCheckoutId(event.checkoutId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReason(event.reason.toAvro())
                .build()
        }

    override fun fromAvro(record: Any): Result<CheckoutEvent, EventDecodeFailed> =
        when (record) {
            is AvroCheckoutStarted -> record.lines.map { it.toCheckoutLine() }.combine().map { lines ->
                CheckoutStarted(
                    checkoutId = CheckoutId(record.checkoutId.toUuid()),
                    createdAt = record.createdAt.toInstant(),
                    cartId = CartId(record.cartId.toUuid()),
                    cartVersion = record.cartVersion,
                    reservationId = ReservationId(record.reservationId.toUuid()),
                    lines,
                    expiresAt = record.expiresAt.toInstant()
                )
            }
            is AvroCheckoutCompletionBegan -> Ok(
                CheckoutCompletionBegan(
                    CheckoutId(record.checkoutId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant()
                )
            )
            is AvroCheckoutCompletionAbandoned -> Ok(
                CheckoutCompletionAbandoned(
                    CheckoutId(record.checkoutId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant()
                )
            )
            is AvroCheckoutCompleted -> Ok(
                CheckoutCompleted(
                    CheckoutId(record.checkoutId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    reservationId = ReservationId(record.reservationId.toUuid())
                )
            )
            is AvroCheckoutEnded -> Ok(
                CheckoutEnded(
                    checkoutId = CheckoutId(record.checkoutId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    reason = record.reason.toEndReason()
                )
            )
            else -> unknown(record)
        }
}

/**
 * Writes a checkout's line.
 *
 * @return the line's record
 */
internal fun CheckoutLine.toAvro(): AvroCheckoutLine =
    AvroCheckoutLine.newBuilder()
        .setProductId(productId.value.toAvro())
        .setQuantity(quantity)
        .setUnitPrice(unitPrice.toAvro())
        .build()

/**
 * Reads a checkout's line.
 *
 * @return the line, or an [EventDecodeFailed] if the domain refuses its price
 */
internal fun AvroCheckoutLine.toCheckoutLine(): Result<CheckoutLine, EventDecodeFailed> =
    unitPrice.toMoney().map { price -> CheckoutLine(ProductId(productId.toUuid()), quantity, price) }

/**
 * Writes why a checkout ended.
 *
 * @return the reason, as the schema's enum
 */
internal fun EndReason.toAvro(): AvroEndReason =
    when (this) {
        EndReason.CANCELLED -> AvroEndReason.CANCELLED
        EndReason.EXPIRED -> AvroEndReason.EXPIRED
        EndReason.CART_CHANGED -> AvroEndReason.CART_CHANGED
    }

/**
 * Reads why a checkout ended.
 *
 * @return the reason
 */
internal fun AvroEndReason.toEndReason(): EndReason =
    when (this) {
        AvroEndReason.CANCELLED -> EndReason.CANCELLED
        AvroEndReason.EXPIRED -> EndReason.EXPIRED
        AvroEndReason.CART_CHANGED -> EndReason.CART_CHANGED
    }
