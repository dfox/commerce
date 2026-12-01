package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.combine
import com.github.michaelbull.result.map
import com.github.michaelbull.result.zip
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderReturn
import io.dfox.commerce.domain.sales.order.ReturnStatus
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.stored.Order as AvroOrder
import io.dfox.commerce.avro.stored.OrderReturn as AvroOrderReturn
import io.dfox.commerce.avro.stored.ReturnStatus as AvroReturnStatus

/** The mapping for an order's current state, with its returns */
object StoredOrderAvro : StoredMapping<Order> {

    override fun toAvro(value: Order): SpecificRecord =
        AvroOrder.newBuilder()
            .setOrderId(value.id.value.toAvro())
            .setVersion(value.version)
            .setCartId(value.cartId.value.toAvro())
            .setPlacedAt(value.placedAt.toAvro())
            .setLines(value.lines.map { it.toAvro() })
            .setCaptureId(value.captureId)
            .setReturns(value.returns.map { it.toAvro() })
            .build()

    override fun fromAvro(record: Any): Result<Order, EventDecodeFailed> =
        when (record) {
            is AvroOrder -> zip(
                { record.lines.map { it.toOrderLine() }.combine() },
                { record.returns.map { it.toOrderReturn() }.combine() }
            ) { lines, returns ->
                Order.restore(
                    id = OrderId(record.orderId.toUuid()),
                    version = record.version,
                    cartId = CartId(record.cartId.toUuid()),
                    placedAt = record.placedAt.toInstant(),
                    lines,
                    captureId = record.captureId,
                    returns
                )
            }
            else -> unknown(record)
        }

    private fun OrderReturn.toAvro(): AvroOrderReturn =
        AvroOrderReturn.newBuilder()
            .setReturnId(id.value.toAvro())
            .setLines(lines.map { it.toAvro() })
            .setStartedAt(startedAt.toAvro())
            .setStatus(
                when (status) {
                    ReturnStatus.Started -> AvroReturnStatus.STARTED
                    ReturnStatus.Restocked -> AvroReturnStatus.RESTOCKED
                    is ReturnStatus.Refunded -> AvroReturnStatus.REFUNDED
                    ReturnStatus.RefundFailed -> AvroReturnStatus.REFUND_FAILED
                }
            )
            .setRefundId((status as? ReturnStatus.Refunded)?.refundId)
            .build()

    private fun AvroOrderReturn.toOrderReturn(): Result<OrderReturn, EventDecodeFailed> =
        lines.map { it.toReturnLine() }.combine().map { lines ->
            OrderReturn(
                id = ReturnId(returnId.toUuid()),
                lines,
                startedAt = startedAt.toInstant(),
                status = when (status) {
                    AvroReturnStatus.STARTED -> ReturnStatus.Started
                    AvroReturnStatus.RESTOCKED -> ReturnStatus.Restocked
                    AvroReturnStatus.REFUNDED -> ReturnStatus.Refunded(
                        refundId ?: throw IllegalStateException("Refunded return $returnId has no refund")
                    )
                    AvroReturnStatus.REFUND_FAILED -> ReturnStatus.RefundFailed
                }
            )
        }
}
