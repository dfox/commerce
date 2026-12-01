package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.combine
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.stored.Checkout as AvroCheckout
import io.dfox.commerce.avro.stored.CheckoutStatus as AvroCheckoutStatus

/** The mapping for a checkout's current state */
object StoredCheckoutAvro : StoredMapping<Checkout> {

    override fun toAvro(value: Checkout): SpecificRecord =
        AvroCheckout.newBuilder()
            .setCheckoutId(value.id.value.toAvro())
            .setVersion(value.version)
            .setCartId(value.cartId.value.toAvro())
            .setCartVersion(value.cartVersion)
            .setReservationId(value.reservationId.value.toAvro())
            .setLines(value.lines.map { it.toAvro() })
            .setExpiresAt(value.expiresAt.toAvro())
            .setStatus(
                when (value.status) {
                    CheckoutStatus.Active -> AvroCheckoutStatus.ACTIVE
                    CheckoutStatus.Completing -> AvroCheckoutStatus.COMPLETING
                    CheckoutStatus.Completed -> AvroCheckoutStatus.COMPLETED
                    is CheckoutStatus.Ended -> AvroCheckoutStatus.ENDED
                }
            )
            .setEndReason((value.status as? CheckoutStatus.Ended)?.reason?.toAvro())
            .setCompletionBeganAt(value.completionBeganAt?.toAvro())
            .build()

    override fun fromAvro(record: Any): Result<Checkout, EventDecodeFailed> =
        when (record) {
            is AvroCheckout -> record.lines.map { it.toCheckoutLine() }.combine().map { lines ->
                Checkout.restore(
                    id = CheckoutId(record.checkoutId.toUuid()),
                    version = record.version,
                    cartId = CartId(record.cartId.toUuid()),
                    cartVersion = record.cartVersion,
                    reservationId = ReservationId(record.reservationId.toUuid()),
                    lines,
                    expiresAt = record.expiresAt.toInstant(),
                    status = record.toStatus(),
                    completionBeganAt = record.completionBeganAt?.toInstant()
                )
            }
            else -> unknown(record)
        }

    private fun AvroCheckout.toStatus(): CheckoutStatus =
        when (status) {
            AvroCheckoutStatus.ACTIVE -> CheckoutStatus.Active
            AvroCheckoutStatus.COMPLETING -> CheckoutStatus.Completing
            AvroCheckoutStatus.COMPLETED -> CheckoutStatus.Completed
            AvroCheckoutStatus.ENDED -> CheckoutStatus.Ended(
                endReason?.toEndReason() ?: throw IllegalStateException("Ended checkout $checkoutId has no reason")
            )
        }
}
