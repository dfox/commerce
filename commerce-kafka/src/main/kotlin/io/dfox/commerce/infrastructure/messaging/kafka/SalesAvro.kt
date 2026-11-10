package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.binding
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.sales.CheckoutPaid as AvroCheckoutPaid
import io.dfox.commerce.avro.sales.RefundIssued as AvroRefundIssued
import io.dfox.commerce.avro.sales.RefundRequested as AvroRefundRequested
import io.dfox.commerce.avro.sales.ReturnAccepted as AvroReturnAccepted
import io.dfox.commerce.avro.sales.SaleRecorded as AvroSaleRecorded
import io.dfox.commerce.avro.sales.SalesLine as AvroSalesLine

/** Sales' integration events, which other contexts read */
internal object SalesAvro : AvroMapping<SalesIntegrationEvent> {

    override fun toAvro(event: SalesIntegrationEvent): SpecificRecord =
        when (event) {
            is SaleRecorded -> AvroSaleRecorded.newBuilder()
                .setOrderId(event.orderId.value.toAvro())
                .setLines(event.lines.map { it.toAvro() })
                .setTotal(event.total.toAvro())
                .build()
            is CheckoutPaid -> AvroCheckoutPaid.newBuilder()
                .setCheckoutId(event.checkoutId.value.toAvro())
                .setReservationId(event.reservationId.value.toAvro())
                .build()
            is ReturnAccepted -> AvroReturnAccepted.newBuilder()
                .setOrderId(event.orderId.value.toAvro())
                .setReturnId(event.returnId.value.toAvro())
                .setRestockId(event.restockId.value.toAvro())
                .setLines(event.lines.map { it.toAvro() })
                .build()
            is RefundRequested -> AvroRefundRequested.newBuilder()
                .setOrderId(event.orderId.value.toAvro())
                .setReturnId(event.returnId.value.toAvro())
                .setCaptureId(event.captureId)
                .setAmount(event.amount.toAvro())
                .build()
            is RefundIssued -> AvroRefundIssued.newBuilder()
                .setOrderId(event.orderId.value.toAvro())
                .setReturnId(event.returnId.value.toAvro())
                .setLines(event.lines.map { it.toAvro() })
                .setAmount(event.amount.toAvro())
                .build()
        }

    override fun fromAvro(record: Any): Result<SalesIntegrationEvent, EventDecodeFailed> =
        when (record) {
            is AvroSaleRecorded -> binding {
                SaleRecorded(
                    OrderId(record.orderId.toUuid()),
                    lines = record.lines.map { it.toSalesLine().bind() },
                    total = record.total.toMoney().bind()
                )
            }
            is AvroCheckoutPaid ->
                Ok(CheckoutPaid(CheckoutId(record.checkoutId.toUuid()), ReservationId(record.reservationId.toUuid())))
            is AvroReturnAccepted -> binding {
                ReturnAccepted(
                    orderId = OrderId(record.orderId.toUuid()),
                    returnId = ReturnId(record.returnId.toUuid()),
                    restockId = RestockId(record.restockId.toUuid()),
                    lines = record.lines.map { it.toSalesLine().bind() }
                )
            }
            is AvroRefundRequested -> binding {
                RefundRequested(
                    orderId = OrderId(record.orderId.toUuid()),
                    returnId = ReturnId(record.returnId.toUuid()),
                    captureId = record.captureId,
                    amount = record.amount.toMoney().bind()
                )
            }
            is AvroRefundIssued -> binding {
                RefundIssued(
                    orderId = OrderId(record.orderId.toUuid()),
                    returnId = ReturnId(record.returnId.toUuid()),
                    lines = record.lines.map { it.toSalesLine().bind() },
                    amount = record.amount.toMoney().bind()
                )
            }
            else -> unknown(record)
        }

    private fun SalesLine.toAvro(): AvroSalesLine =
        AvroSalesLine.newBuilder()
            .setProductId(productId.value.toAvro())
            .setQuantity(quantity)
            .setLineTotal(lineTotal.toAvro())
            .build()

    private fun AvroSalesLine.toSalesLine(): Result<SalesLine, EventDecodeFailed> =
        lineTotal.toMoney().map { total -> SalesLine(ProductId(productId.toUuid()), quantity, total) }
}
